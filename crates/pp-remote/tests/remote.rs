//! The remote control end to end: TLS, pairing, the WebSocket, and a phone's queue played
//! from the phone's own HTTP server, bit for bit.

use std::io::{BufRead, BufReader, Read, Write};
use std::net::TcpListener;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::Arc;
use std::sync::mpsc;
use std::thread;
use std::time::{Duration, Instant};

use futures_util::{SinkExt, StreamExt};
use parking_lot::Mutex;
use pp_engine::testing::CaptureBackend;
use pp_engine::{Engine, EngineConfig, OutputSettings, PlaybackStatus, QueueItem};
use pp_remote::{Host, RemoteConfig, RemoteServer, RemoteVolume};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{DigitallySignedStruct, SignatureScheme};
use sha2::{Digest, Sha256};
use tokio_tungstenite::tungstenite::Message as Ws;
use tokio_tungstenite::tungstenite::client::IntoClientRequest;

struct TestHost {
    engine: Engine,
    volume: Mutex<RemoteVolume>,
}

impl Host for TestHost {
    fn engine(&self) -> &Engine {
        &self.engine
    }
    fn volume(&self) -> Option<RemoteVolume> {
        Some(self.volume.lock().clone())
    }
    fn set_volume(&self, db: f32) -> Result<(), String> {
        self.volume.lock().db = db;
        Ok(())
    }
    fn set_muted(&self, muted: bool) -> Result<(), String> {
        self.volume.lock().muted = muted;
        Ok(())
    }
    fn library_art(&self, _hash: &str, _size: u32) -> Option<Vec<u8>> {
        None
    }
    fn library_items(&self, ids: &[u32]) -> Vec<QueueItem> {
        ids.iter()
            .map(|id| QueueItem {
                title: Some(format!("Track {id}")),
                track_id: Some(*id),
                ..QueueItem::from(PathBuf::from(format!("/music/{id}.flac")))
            })
            .collect()
    }
}

struct Rig {
    server: Arc<RemoteServer>,
    host: Arc<TestHost>,
    backend: Arc<CaptureBackend>,
    _dir: tempfile::TempDir,
}

fn rig() -> Rig {
    let dir = tempfile::tempdir().unwrap();
    // In real time: unpaced, a short track can start and finish between two looks.
    let backend = Arc::new(CaptureBackend::new(CaptureBackend::typical_dac()).paced(1.0));
    let (tx, rx) = mpsc::channel();
    let engine = Engine::with_config(
        backend.clone(),
        OutputSettings {
            exclusive: true,
            ..OutputSettings::default()
        },
        EngineConfig {
            preroll_ms: 0,
            ..EngineConfig::default()
        },
        move |e| {
            let _ = tx.send(e);
        },
    );
    let host = Arc::new(TestHost {
        engine,
        volume: Mutex::new(RemoteVolume {
            kind: "app".into(),
            db: 0.0,
            min: -60.0,
            max: 0.0,
            step: 0.5,
            muted: false,
        }),
    });
    let server = Arc::new(
        RemoteServer::start(
            RemoteConfig {
                name: "TEST-PC".into(),
                host_name: "test-pc".into(),
                id: "test-id".into(),
                version: "0.1.0".into(),
                data_dir: dir.path().to_path_buf(),
                port: 0,
                jam_tracks_dir: dir.path().join("jam-tracks"),
            },
            host.clone(),
        )
        .unwrap(),
    );
    let publisher = server.clone();
    thread::spawn(move || {
        for event in rx {
            publisher.publish(&event);
        }
    });
    Rig {
        server,
        host,
        backend,
        _dir: dir,
    }
}

/// HTTPS without certificate checks: these tests check the fingerprint themselves.
fn https() -> ureq::Agent {
    ureq::Agent::config_builder()
        .tls_config(
            ureq::tls::TlsConfig::builder()
                .disable_verification(true)
                .build(),
        )
        .http_status_as_error(false)
        .build()
        .into()
}

fn base(rig: &Rig) -> String {
    format!("https://127.0.0.1:{}", rig.server.port())
}

fn pair(rig: &Rig) -> String {
    let code = rig.server.pairing().new_code();
    let mut resp = https()
        .post(format!("{}/v1/pair", base(rig)))
        .send_json(serde_json::json!({"code": code, "deviceId": "phone-1", "deviceName": "Pixel"}))
        .unwrap();
    assert_eq!(resp.status(), 200);
    let body: serde_json::Value = resp.body_mut().read_json().unwrap();
    body["token"].as_str().unwrap().to_string()
}

/// Accepts the server's certificate and remembers it, like a phone pinning it on pairing.
#[derive(Debug, Default)]
struct Pin(std::sync::Mutex<Option<Vec<u8>>>);

impl ServerCertVerifier for Pin {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _: &[CertificateDer<'_>],
        _: &ServerName<'_>,
        _: &[u8],
        _: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        *self.0.lock().unwrap() = Some(end_entity.to_vec());
        Ok(ServerCertVerified::assertion())
    }
    fn verify_tls12_signature(
        &self,
        _: &[u8],
        _: &CertificateDer<'_>,
        _: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        Ok(HandshakeSignatureValid::assertion())
    }
    fn verify_tls13_signature(
        &self,
        _: &[u8],
        _: &CertificateDer<'_>,
        _: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        Ok(HandshakeSignatureValid::assertion())
    }
    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        rustls::crypto::ring::default_provider()
            .signature_verification_algorithms
            .supported_schemes()
    }
}

type Socket =
    tokio_tungstenite::WebSocketStream<tokio_rustls::client::TlsStream<tokio::net::TcpStream>>;

async fn connect(rig: &Rig, token: &str) -> (Socket, Vec<u8>) {
    let pin = Arc::new(Pin::default());
    let config = rustls::ClientConfig::builder_with_provider(Arc::new(
        rustls::crypto::ring::default_provider(),
    ))
    .with_safe_default_protocol_versions()
    .unwrap()
    .dangerous()
    .with_custom_certificate_verifier(pin.clone())
    .with_no_client_auth();
    let tcp = tokio::net::TcpStream::connect(("127.0.0.1", rig.server.port()))
        .await
        .unwrap();
    let tls = tokio_rustls::TlsConnector::from(Arc::new(config))
        .connect(ServerName::try_from("localhost").unwrap(), tcp)
        .await
        .unwrap();
    let mut request = format!("wss://localhost:{}/v1/ws", rig.server.port())
        .into_client_request()
        .unwrap();
    request
        .headers_mut()
        .insert("Authorization", format!("Bearer {token}").parse().unwrap());
    let (socket, _) = tokio_tungstenite::client_async(request, tls).await.unwrap();
    let cert = pin.0.lock().unwrap().clone().unwrap();
    (socket, cert)
}

/// The next message of `kind`, skipping others (positions, states).
async fn next_of(socket: &mut Socket, kind: &str) -> serde_json::Value {
    let deadline = tokio::time::Instant::now() + Duration::from_secs(20);
    loop {
        let msg = tokio::time::timeout_at(deadline, socket.next())
            .await
            .unwrap_or_else(|_| panic!("no {kind} message"))
            .unwrap()
            .unwrap();
        if let Ws::Text(text) = msg {
            let v: serde_json::Value = serde_json::from_str(&text).unwrap();
            if v["type"] == kind {
                return v;
            }
        }
    }
}

async fn send(socket: &mut Socket, command: serde_json::Value) {
    socket
        .send(Ws::Text(command.to_string().into()))
        .await
        .unwrap();
}

#[tokio::test(flavor = "multi_thread")]
async fn pairing_then_following_and_driving_the_player() {
    let rig = rig();
    let agent = https();

    let info: serde_json::Value = agent
        .get(format!("{}/v1/info", base(&rig)))
        .call()
        .unwrap()
        .body_mut()
        .read_json()
        .unwrap();
    assert_eq!(info["name"], "TEST-PC");
    assert_eq!(info["protocol"], 1);

    // Nothing without pairing.
    let resp = agent
        .get(format!("{}/v1/queue", base(&rig)))
        .call()
        .unwrap();
    assert_eq!(resp.status(), 401);
    let closed = agent
        .post(format!("{}/v1/pair", base(&rig)))
        .send_json(serde_json::json!({"code": "123456", "deviceId": "x", "deviceName": "X"}))
        .unwrap();
    assert_eq!(closed.status(), 410, "no code shown on the PC");
    let code = rig.server.pairing().new_code();
    let wrong = if code == "000000" { "000001" } else { "000000" };
    let resp = agent
        .post(format!("{}/v1/pair", base(&rig)))
        .send_json(serde_json::json!({"code": wrong, "deviceId": "x", "deviceName": "X"}))
        .unwrap();
    assert_eq!(resp.status(), 403);
    rig.server.pairing().close();

    let token = pair(&rig);
    let resp = agent
        .get(format!("{}/v1/queue", base(&rig)))
        .header("Authorization", &format!("Bearer {token}"))
        .call()
        .unwrap();
    assert_eq!(resp.status(), 200);

    let (mut socket, cert) = connect(&rig, &token).await;
    let fingerprint: String = Sha256::digest(&cert)
        .iter()
        .map(|b| format!("{b:02x}"))
        .collect();
    assert_eq!(
        info["fingerprint"], fingerprint,
        "the certificate a phone pins is the one served"
    );

    let hello = next_of(&mut socket, "hello").await;
    assert_eq!(hello["server"]["id"], "test-id");
    let state = next_of(&mut socket, "state").await;
    assert_eq!(state["state"]["status"], "stopped");
    let volume = next_of(&mut socket, "volume").await;
    assert_eq!(volume["volume"]["db"], 0.0);

    send(
        &mut socket,
        serde_json::json!({"cmd": "setVolume", "db": -12.5}),
    )
    .await;
    let volume = next_of(&mut socket, "volume").await;
    assert_eq!(volume["volume"]["db"], -12.5);
    assert_eq!(rig.host.volume.lock().db, -12.5);

    send(&mut socket, serde_json::json!({"cmd": "eject"})).await;
    let error = next_of(&mut socket, "error").await;
    assert!(error["message"].as_str().unwrap().contains("not a command"));
}

/// Serves one file over plain HTTP with Range support, like the phone's file server.
fn phone_server(file: PathBuf) -> (String, Arc<std::sync::Mutex<Vec<String>>>) {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let base = format!("http://{}", listener.local_addr().unwrap());
    let seen = Arc::new(std::sync::Mutex::new(Vec::new()));
    let log = seen.clone();
    thread::spawn(move || {
        let data = std::fs::read(&file).unwrap();
        for stream in listener.incoming() {
            let Ok(mut stream) = stream else { continue };
            let data = data.clone();
            let log = log.clone();
            thread::spawn(move || {
                let mut reader = BufReader::new(stream.try_clone().unwrap());
                let mut first = String::new();
                if reader.read_line(&mut first).is_err() {
                    return;
                }
                let mut from = 0usize;
                loop {
                    let mut line = String::new();
                    if reader.read_line(&mut line).unwrap_or(0) <= 2 {
                        break;
                    }
                    let lower = line.to_ascii_lowercase();
                    if let Some(range) = lower.strip_prefix("range: bytes=") {
                        from = range.split('-').next().unwrap().trim().parse().unwrap_or(0);
                    }
                }
                log.lock().unwrap().push(first.trim().to_string());
                let from = from.min(data.len());
                let body = &data[from..];
                let head = if from > 0 {
                    format!(
                        "HTTP/1.1 206 Partial Content\r\nContent-Range: bytes {from}-{}/{}\r\n",
                        data.len() - 1,
                        data.len()
                    )
                } else {
                    "HTTP/1.1 200 OK\r\n".to_string()
                };
                let _ = write!(
                    stream,
                    "{head}Content-Type: audio/flac\r\nAccept-Ranges: bytes\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                let _ = stream.write_all(body);
                let _ = stream.read(&mut [0u8; 1]);
            });
        }
    });
    (base, seen)
}

fn ffmpeg(args: &[&str]) -> Vec<u8> {
    let bin = std::env::var("PP_FFMPEG").unwrap_or_else(|_| "ffmpeg".into());
    let out = Command::new(bin)
        .args(["-hide_banner", "-v", "error", "-y"])
        .args(args)
        .output()
        .expect("run ffmpeg");
    assert!(
        out.status.success(),
        "{}",
        String::from_utf8_lossy(&out.stderr)
    );
    out.stdout
}

fn flac(dir: &Path) -> PathBuf {
    let path = dir.join("song.flac");
    ffmpeg(&[
        "-f",
        "lavfi",
        "-i",
        "sine=f=440:r=44100:d=0.6",
        "-ac",
        "2",
        "-c:a",
        "flac",
        "-sample_fmt",
        "s16",
        path.to_str().unwrap(),
    ]);
    path
}

#[tokio::test(flavor = "multi_thread")]
async fn a_phone_hands_its_queue_over_and_it_plays_bit_perfect() {
    let rig = rig();
    let dir = tempfile::tempdir().unwrap();
    let file = flac(dir.path());
    let (phone, requests) = phone_server(file.clone());
    let token = pair(&rig);
    let (mut socket, _) = connect(&rig, &token).await;

    // Only the phone's own files: another address is refused.
    send(
        &mut socket,
        serde_json::json!({"cmd": "load", "items": [{"url": "http://127.0.0.2:9/x.flac"}]}),
    )
    .await;
    let error = next_of(&mut socket, "error").await;
    assert!(
        error["message"]
            .as_str()
            .unwrap()
            .contains("must come from the phone")
    );

    send(
        &mut socket,
        serde_json::json!({
            "cmd": "load",
            "items": [{"url": format!("{phone}/file/1?auth=secret"), "title": "From the phone"}],
            "start": 0,
            "positionMs": 0
        }),
    )
    .await;

    let deadline = Instant::now() + Duration::from_secs(30);
    let mut seen_playing = false;
    loop {
        let s = rig.host.engine.snapshot();
        if s.status == PlaybackStatus::Playing {
            seen_playing = true;
            assert_eq!(s.track.as_ref().unwrap().title, "From the phone");
        }
        if seen_playing && s.status == PlaybackStatus::Stopped {
            break;
        }
        assert!(
            Instant::now() < deadline,
            "playback didn't finish: {:?}, streams opened {}, requests {:?}",
            s.status,
            rig.backend.opened.lock().len(),
            requests.lock().unwrap()
        );
        tokio::time::sleep(Duration::from_millis(20)).await;
    }

    let reference = ffmpeg(&["-i", file.to_str().unwrap(), "-f", "s16le", "-"]);
    let captured = rig.backend.take_captured();
    assert_eq!(rig.backend.opened.lock()[0].format.sample_rate, 44_100);
    assert!(
        captured == reference,
        "the phone's file reaches the DAC untouched"
    );
    assert!(
        requests
            .lock()
            .unwrap()
            .iter()
            .all(|r| r.starts_with("GET /file/1?auth=secret")),
        "{:?}",
        requests.lock().unwrap()
    );
}

fn queue(rig: &Rig, token: &str) -> serde_json::Value {
    https()
        .get(format!("{}/v1/queue", base(rig)))
        .header("Authorization", &format!("Bearer {token}"))
        .call()
        .unwrap()
        .body_mut()
        .read_json()
        .unwrap()
}

fn join(rig: &Rig, secret: &str, device: &str) -> (u16, serde_json::Value) {
    let mut resp = https()
        .post(format!("{}/v1/jam/join", base(rig)))
        .send_json(serde_json::json!({"secret": secret, "deviceId": device, "name": "Petr"}))
        .unwrap();
    let status = resp.status().as_u16();
    let body = resp
        .body_mut()
        .read_json()
        .unwrap_or(serde_json::Value::Null);
    (status, body)
}

#[tokio::test(flavor = "multi_thread")]
async fn a_jam_lets_guests_in_by_its_secret_and_only_as_far_as_allowed() {
    let rig = rig();
    let owner = pair(&rig);
    let (mut owner_ws, _) = connect(&rig, &owner).await;
    assert!(next_of(&mut owner_ws, "jam").await["jam"].is_null());

    // The owner's phone starts it; the link carries the secret after '#'.
    send(&mut owner_ws, serde_json::json!({"cmd": "jamStart"})).await;
    let jam = next_of(&mut owner_ws, "jam").await;
    let link = jam["jam"]["link"].as_str().unwrap().to_owned();
    assert!(link.starts_with(pp_remote::JAM_PAGE));
    let fragment = link.split_once('#').unwrap().1;
    let secret = fragment
        .split('&')
        .find_map(|kv| kv.strip_prefix("s="))
        .unwrap()
        .to_owned();
    assert!(fragment.contains("&n=TEST-PC"));

    assert_eq!(join(&rig, "not the secret", "guest-phone").0, 410);
    let (status, joined) = join(&rig, &secret, "guest-phone");
    assert_eq!(status, 200);
    let guest = joined["token"].as_str().unwrap().to_owned();
    let guest_id = joined["guestId"].as_str().unwrap().to_owned();
    assert_eq!(
        next_of(&mut owner_ws, "jam").await["jam"]["guests"][0]["name"],
        "Petr"
    );

    // A guest follows the player and sees their permissions; they hold no owner powers.
    let (mut guest_ws, _) = connect(&rig, &guest).await;
    let view = next_of(&mut guest_ws, "guest").await;
    assert_eq!(view["guest"]["permissions"]["addTracks"], true);
    assert_eq!(view["guest"]["permissions"]["controlPlayback"], false);
    send(&mut guest_ws, serde_json::json!({"cmd": "play"})).await;
    assert!(
        next_of(&mut guest_ws, "error").await["message"]
            .as_str()
            .unwrap()
            .contains("control playback")
    );
    send(
        &mut guest_ws,
        serde_json::json!({"cmd": "setVolume", "db": -3.0}),
    )
    .await;
    assert!(
        next_of(&mut guest_ws, "error").await["message"]
            .as_str()
            .unwrap()
            .contains("Only the owner")
    );

    // Their tracks go to the end of the queue with their name; only they may change them.
    send(
        &mut owner_ws,
        serde_json::json!({"cmd": "queueAdd", "trackIds": [1]}),
    )
    .await;
    send(
        &mut guest_ws,
        serde_json::json!({"cmd": "queueAdd", "trackIds": [7, 8]}),
    )
    .await;
    let deadline = Instant::now() + Duration::from_secs(10);
    let rows = loop {
        let rows = queue(&rig, &guest);
        if rows.as_array().unwrap().len() == 3 || Instant::now() > deadline {
            break rows;
        }
        tokio::time::sleep(Duration::from_millis(50)).await;
    };
    assert_eq!(rows[1]["title"], "Track 7");
    assert_eq!(rows[1]["addedBy"], "Petr");
    assert_eq!(rows[1]["guestId"], guest_id.as_str());
    assert!(rows[0]["addedBy"].is_null());
    let owners_track = rows[0]["id"].as_u64().unwrap();
    send(
        &mut guest_ws,
        serde_json::json!({"cmd": "queueRemove", "id": owners_track}),
    )
    .await;
    assert!(
        next_of(&mut guest_ws, "error").await["message"]
            .as_str()
            .unwrap()
            .contains("isn't yours")
    );

    // Permissions change while the jam runs.
    send(&mut owner_ws, serde_json::json!({"cmd": "jamPermissions", "permissions": {"addTracks": false, "changeOwnTracks": true, "controlPlayback": true}})).await;
    let view = next_of(&mut guest_ws, "guest").await;
    assert_eq!(view["guest"]["permissions"]["controlPlayback"], true);
    send(
        &mut guest_ws,
        serde_json::json!({"cmd": "queueAdd", "trackIds": [9]}),
    )
    .await;
    assert!(
        next_of(&mut guest_ws, "error").await["message"]
            .as_str()
            .unwrap()
            .contains("add tracks")
    );

    // Removed: the connection closes, the token dies, their upcoming tracks go.
    send(
        &mut owner_ws,
        serde_json::json!({"cmd": "jamRemoveGuest", "guestId": guest_id}),
    )
    .await;
    assert_eq!(
        next_of(&mut guest_ws, "jamClosed").await["reason"],
        "removed"
    );
    let resp = https()
        .get(format!("{}/v1/queue", base(&rig)))
        .header("Authorization", &format!("Bearer {guest}"))
        .call()
        .unwrap();
    assert_eq!(resp.status(), 401);
    assert_eq!(queue(&rig, &owner).as_array().unwrap().len(), 1);

    // Coming back takes the owner's yes.
    let (status, waiting) = join(&rig, &secret, "guest-phone");
    assert_eq!(status, 202);
    let request = waiting["requestId"].as_str().unwrap().to_owned();
    // (Earlier changes were announced too: the first announcement with the request.)
    let jam = loop {
        let jam = next_of(&mut owner_ws, "jam").await;
        if !jam["jam"]["requests"][0].is_null() {
            break jam;
        }
    };
    assert_eq!(jam["jam"]["requests"][0]["id"], request.as_str());
    assert_eq!(jam["jam"]["requests"][0]["name"], "Petr");
    send(
        &mut owner_ws,
        serde_json::json!({"cmd": "jamAnswer", "requestId": request, "allow": true}),
    )
    .await;
    let mut resp = https()
        .get(format!("{}/v1/jam/requests/{request}", base(&rig)))
        .call()
        .unwrap();
    let deadline = Instant::now() + Duration::from_secs(10);
    while resp.status() == 202 && Instant::now() < deadline {
        tokio::time::sleep(Duration::from_millis(50)).await;
        resp = https()
            .get(format!("{}/v1/jam/requests/{request}", base(&rig)))
            .call()
            .unwrap();
    }
    assert_eq!(resp.status(), 200);
    let back: serde_json::Value = resp.body_mut().read_json().unwrap();
    let (mut back_ws, _) = connect(&rig, back["token"].as_str().unwrap()).await;
    next_of(&mut back_ws, "guest").await;

    // Ended: every guest is out, the old QR code with them.
    send(&mut owner_ws, serde_json::json!({"cmd": "jamEnd"})).await;
    assert_eq!(next_of(&mut back_ws, "jamClosed").await["reason"], "ended");
    while !next_of(&mut owner_ws, "jam").await["jam"].is_null() {}
    assert_eq!(join(&rig, &secret, "guest-phone").0, 410);
    assert!(rig.server.jam().is_none());
}

fn upload(rig: &Rig, token: &str, query: &str, bytes: &[u8]) -> (u16, String) {
    let mut resp = https()
        .post(format!("{}/v1/jam/tracks?{query}", base(rig)))
        .header("Authorization", &format!("Bearer {token}"))
        .send(bytes)
        .unwrap();
    let status = resp.status().as_u16();
    (status, resp.body_mut().read_to_string().unwrap_or_default())
}

#[tokio::test(flavor = "multi_thread")]
async fn a_jams_phone_tracks_are_copies_that_go_when_it_ends() {
    let rig = rig();
    let dir = tempfile::tempdir().unwrap();
    let original = std::fs::read(flac(dir.path())).unwrap();
    let owner = pair(&rig);
    assert_eq!(upload(&rig, &owner, "name=a.flac", &original).0, 409);

    let link = rig.server.jam_start().link;
    let secret = link
        .split_once('#')
        .unwrap()
        .1
        .split('&')
        .find_map(|kv| kv.strip_prefix("s="))
        .unwrap()
        .to_owned();
    let (_, joined) = join(&rig, &secret, "guest-phone");
    let guest = joined["token"].as_str().unwrap().to_owned();

    // The guest's own file, byte for byte, at the end of the queue with their name.
    let (status, _) = upload(
        &rig,
        &guest,
        "name=My%20Song.FLAC&artist=Band&durationMs=600",
        &original,
    );
    assert_eq!(status, 204);
    let rows = queue(&rig, &owner);
    assert_eq!(rows[0]["title"], "My Song");
    assert_eq!(rows[0]["artist"], "Band");
    assert_eq!(rows[0]["addedBy"], "Petr");
    let copy = PathBuf::from(rows[0]["path"].as_str().unwrap());
    assert!(copy.starts_with(rig._dir.path().join("jam-tracks")));
    assert_eq!(copy.extension().unwrap(), "flac");
    assert_eq!(std::fs::read(&copy).unwrap(), original);

    // A hand-over would replace everyone's queue: the owner's phone sends copies too.
    let (mut owner_ws, _) = connect(&rig, &owner).await;
    send(
        &mut owner_ws,
        serde_json::json!({"cmd": "load", "items": [{"url": "http://127.0.0.1:9/x.flac"}]}),
    )
    .await;
    assert!(
        next_of(&mut owner_ws, "error").await["message"]
            .as_str()
            .unwrap()
            .contains("copies")
    );
    assert_eq!(upload(&rig, &owner, "name=b.flac", &original).0, 204);
    assert!(queue(&rig, &owner)[1]["addedBy"].is_null());

    rig.server
        .jam_permissions(pp_remote::jam::GuestPermissions {
            add_tracks: false,
            ..Default::default()
        });
    assert_eq!(upload(&rig, &guest, "name=c.flac", &original).0, 403);

    // Ended: the copies leave the queue (the current one too) and the disk.
    assert_eq!(
        rig.host.engine.snapshot().current_id,
        rows[0]["id"].as_u64().map(|i| i as u32)
    );
    rig.server.jam_end();
    let deadline = Instant::now() + Duration::from_secs(10);
    while (!queue(&rig, &owner).as_array().unwrap().is_empty() || copy.exists())
        && Instant::now() < deadline
    {
        tokio::time::sleep(Duration::from_millis(50)).await;
    }
    assert!(queue(&rig, &owner).as_array().unwrap().is_empty());
    assert!(rig.host.engine.snapshot().current_id.is_none());
    assert!(!copy.exists());
}

#[tokio::test(flavor = "multi_thread")]
async fn guests_never_learn_where_the_pc_keeps_its_files() {
    let rig = rig();
    let dir = tempfile::tempdir().unwrap();
    let file = flac(dir.path());
    let owner = pair(&rig);
    let link = rig.server.jam_start().link;
    let secret = link
        .split_once('#')
        .unwrap()
        .1
        .split('&')
        .find_map(|kv| kv.strip_prefix("s="))
        .unwrap()
        .to_owned();
    let (_, joined) = join(&rig, &secret, "guest-phone");
    let guest = joined["token"].as_str().unwrap().to_owned();
    let (mut owner_ws, _) = connect(&rig, &owner).await;
    let (mut guest_ws, _) = connect(&rig, &guest).await;
    next_of(&mut owner_ws, "jam").await;
    next_of(&mut guest_ws, "guest").await;

    // One track that plays, then one whose file is gone (`TestHost`'s library tracks).
    rig.host
        .engine
        .enqueue(vec![QueueItem::from(file.clone())], false);
    send(
        &mut owner_ws,
        serde_json::json!({"cmd": "queueAdd", "trackIds": [1]}),
    )
    .await;
    send(&mut owner_ws, serde_json::json!({"cmd": "play"})).await;

    // The owner's phone knows its own tracks by their path, so it keeps it.
    let path = file.display().to_string();
    let playing = async |socket: &mut Socket| loop {
        let state = next_of(socket, "state").await["state"].take();
        if !state["track"].is_null() {
            break state;
        }
    };
    assert_eq!(playing(&mut owner_ws).await["track"]["path"], path.as_str());
    let state = playing(&mut guest_ws).await;
    assert_eq!(state["track"]["title"], "song");
    assert_eq!(state["track"]["path"], "");

    let rows = queue(&rig, &owner);
    assert_eq!(rows[0]["path"], path.as_str());
    assert_eq!(rows[1]["path"], "/music/1.flac");
    let rows = queue(&rig, &guest);
    assert_eq!(rows[1]["title"], "Track 1");
    assert_eq!(rows[0]["path"], "");
    assert_eq!(rows[1]["path"], "");

    // The state a guest gets on connecting.
    let (mut late_ws, _) = connect(&rig, &guest).await;
    let state = next_of(&mut late_ws, "state").await;
    assert_eq!(state["state"]["queueLength"], 2);
    assert!(!state.to_string().contains(dir.path().to_str().unwrap()));

    // Why the music moved on, without the file's name in it.
    let error = next_of(&mut owner_ws, "error").await;
    assert_eq!(error["code"], "trackFailed");
    assert!(error["message"].as_str().unwrap().contains("/music/1.flac"));
    let error = next_of(&mut guest_ws, "error").await;
    assert_eq!(error["code"], "trackFailed");
    assert_eq!(error["message"], "A track couldn't be played.");
}
