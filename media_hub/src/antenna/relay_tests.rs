//! The relay against a pretend HDHomeRun: one tune shared by every box, the lineup with the guide's
//! logos, and a busy tuner.

use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;

use axum::Router;
use axum::body::{Body, Bytes};
use axum::extract::Path;
use axum::http::{Request, StatusCode};
use axum::routing::get;
use futures_util::StreamExt;
use tower::ServiceExt;

use crate::access::Conn;
use crate::hub::Options;

/// A pretend tuner on a free port: channel 5.1 streams TS packets, 9.1 says all tuners are busy.
async fn pretend_tuner(tunes: Arc<AtomicUsize>) -> u16 {
    let app = Router::new()
        .route("/discover.json", get(|| async { r#"{"DeviceAuth":"secret","ModelNumber":"HDHR5-4US","TunerCount":4}"# }))
        .route("/lineup.json", get(|| async {
            r#"[{"GuideNumber":"5.1","GuideName":"WEWS","HD":1},{"GuideNumber":"7.1","GuideName":"Locked","DRM":1}]"#
        }))
        .route("/guide.php", get(|| async {
            r#"[{"GuideNumber":"5.1","Affiliate":"ABC","ImageURL":"http://logo/5.png","Guide":[{"StartTime":1,"EndTime":2,"Title":"News"}]}]"#
        }))
        .route("/auto/{channel}", get(move |Path(channel): Path<String>| {
            let tunes = tunes.clone();
            async move {
                if channel == "v9.1" {
                    return axum::response::Response::builder().status(503).body(Body::empty()).unwrap();
                }
                tunes.fetch_add(1, Ordering::SeqCst);
                let packets = futures_util::stream::unfold(0u8, |cc| async move {
                    tokio::time::sleep(Duration::from_millis(5)).await;
                    let mut p = vec![0u8; 188];
                    p[0] = 0x47;
                    p[1] = 0x01;
                    p[3] = 0x10 | (cc & 0x0F);
                    Some((Ok::<_, std::io::Error>(Bytes::from(p)), cc.wrapping_add(1)))
                });
                axum::response::Response::new(Body::from_stream(packets))
            }
        }));
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let port = listener.local_addr().unwrap().port();
    tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    port
}

fn watch(app: &crate::App, path: &str) -> impl Future<Output = axum::response::Response> {
    let mut req = Request::builder().uri(path).body(Body::empty()).unwrap();
    req.extensions_mut().insert(Conn { peer: "192.168.1.232:4000".parse().unwrap(), tls: false });
    crate::router(app.clone()).oneshot(req).map(|r| r.unwrap())
}

use futures_util::FutureExt;

#[tokio::test]
async fn one_tune_for_every_box() {
    let tunes = Arc::new(AtomicUsize::new(0));
    let port = pretend_tuner(tunes.clone()).await;
    let d = tempfile::tempdir().unwrap();
    let mut app = crate::router_tests::test_app(d.path(), Options::default());
    app.antenna = super::Antenna::with(&format!("127.0.0.1:{port}"), &app.hub, port, &format!("http://127.0.0.1:{port}/guide.php"));

    let (status, _, body) = crate::router_tests::call(&app, "GET", "/antenna/lineup.json", "192.168.1.232", false).await;
    assert_eq!(status, StatusCode::OK);
    assert_eq!(
        body,
        r#"[{"number":"5.1","name":"WEWS","logo":"http://logo/5.png","affiliate":"ABC","hd":true,"stream":"/antenna/stream/5.1"}]"#.to_owned() + "\n"
    );
    let (_, _, guide) = crate::router_tests::call(&app, "GET", "/antenna/guide.json", "192.168.1.232", false).await;
    assert_eq!(guide, "{\"5.1\":[{\"title\":\"News\",\"start\":1,\"end\":2}]}\n");

    let first = watch(&app, "/antenna/stream/5.1").await;
    assert_eq!(first.headers()["content-type"], "video/mp2t");
    let mut first = first.into_body().into_data_stream();
    let mut got = 0;
    while got < 188 * 5 {
        got += first.next().await.unwrap().unwrap().len();
    }
    let mut second = watch(&app, "/antenna/stream/5.1").await.into_body().into_data_stream();
    // The second box starts with what's already been read.
    let backlog = second.next().await.unwrap().unwrap();
    assert_eq!(backlog[0], 0x47);
    assert_eq!(tunes.load(Ordering::SeqCst), 1, "both boxes on one tune");
    assert_eq!(app.antenna.active_streams().len(), 1);
    let (_, _, status) = crate::router_tests::call(&app, "GET", "/antenna/status.json", "192.168.1.232", false).await;
    let status: serde_json::Value = serde_json::from_str(&status).unwrap();
    assert_eq!(status["streams"][0]["viewers"], serde_json::json!(["192.168.1.232", "192.168.1.232"]));
    assert_eq!(status["hdhomerun"]["ModelNumber"], "HDHR5-4US");
    assert!(status["hdhomerun"].get("DeviceAuth").is_none(), "the credential stays out");
    assert_eq!(status["streams"][0]["lost"], 0);
    drop(first);
    drop(second);

    let (status, _, body) = crate::router_tests::call(&app, "GET", "/antenna/stream/9.1", "192.168.1.232", false).await;
    assert_eq!((status, body.as_str()), (StatusCode::SERVICE_UNAVAILABLE, "all the tuners are in use\n"));
}
