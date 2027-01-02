//! Media Hub: updates and logs for the TV and Music apps, the antenna's channels, a music library with
//! getting new music, and a movie catalog. One program on port 8765 (plain HTTP and TLS on the same
//! port) and optionally an HTTPS port with a real certificate. hub.md describes every endpoint and file.
//!
//! Flags (each also an environment variable), for running a second copy beside the first on a copy of
//! its files:
//!   --port 8765 (PORT)   --root /share/media-hub   --share /share   --ssl /ssl   --data /data

#[macro_use]
mod macros {
    /// Prints a line to the container's log.
    macro_rules! logf {
        ($($t:tt)*) => { $crate::logf(&format!($($t)*)) };
    }
}

pub mod access;
pub mod admin;
pub mod antenna;
pub mod apps;
pub mod catalog;
pub mod eventlog;
pub mod hub;
pub mod listen;
pub mod memory;
pub mod music;
pub mod notify;
pub mod ondemand;
pub mod share;
pub mod stremio;

use std::path::PathBuf;
use std::sync::Arc;
use std::time::Instant;

use axum::Router;
use axum::extract::Request;
use axum::middleware::{self, Next};
use axum::response::Response;
use axum::routing::{get, post};

use crate::access::{Access, conn_of};
use crate::hub::{Hub, Options, Paths, Shared};

pub const VERSION: &str = env!("CARGO_PKG_VERSION");

/// Prints a line to the container's log (stdout), with the time as Go's log package wrote it.
pub fn logf(text: &str) {
    println!("{} {text}", chrono::Local::now().format("%Y/%m/%d %H:%M:%S"));
}

/// Everything a handler can reach.
#[derive(Clone)]
pub struct App {
    pub hub: Shared,
    pub access: Arc<Access>,
    pub boxes: Arc<apps::Boxes>,
    pub shares: Arc<share::Shares>,
    pub antenna: Arc<antenna::Antenna>,
    pub music: Arc<music::Library>,
    pub fetcher: Arc<music::fetch::Fetcher>,
    pub catalog: Arc<catalog::Catalog>,
    pub ondemand: Arc<ondemand::OnDemand>,
    pub files: Arc<catalog::files::FileTrack>,
    pub devices: Arc<catalog::devices::DeviceTrack>,
}

/// The routes, behind the guard and the request log.
pub fn router(app: App) -> Router {
    Router::new()
        .route("/update/{*rest}", get(apps::updates))
        .route("/update/", get(apps::updates))
        .route("/install", get(apps::install))
        .route("/", get(apps::install))
        .route("/music/install", get(apps::music_install))
        .route("/diagnostics", post(apps::receive_diagnostics))
        .route("/diagnostics/", get(apps::diagnostics_files))
        .route("/diagnostics/{*rest}", get(apps::diagnostics_files))
        .route("/health", get(apps::health))
        .route("/share/{id}", get(share::take).put(share::put))
        .route("/antenna/lineup.json", get(antenna::serve_lineup))
        .route("/antenna/guide.json", get(antenna::serve_guide))
        .route("/antenna/stream/{number}", get(antenna::serve_stream))
        .route("/antenna/status.json", get(antenna::serve_status))
        .route("/music/library.json", get(music::serve_library))
        .route("/music/track/{id}", get(music::serve_track))
        .route("/music/art/{id}", get(music::serve_art))
        .route("/music/wave/{id}", get(music::serve_wave))
        .route("/music/lookup", get(music::brainz::serve_lookup))
        .route("/music/album/{id}", get(music::brainz::serve_album))
        .route("/music/cover/{id}", get(music::brainz::serve_cover))
        .route("/music/fetch", post(music::fetch::serve_fetch))
        .route("/music/fetches", get(music::fetch::serve_fetches))
        .route("/music/remove", post(music::remove::serve_remove))
        .route("/catalog/rows", get(catalog::serve_rows))
        .route("/catalog/movie/{id}", get(catalog::record::serve_movie_record))
        .route("/catalog/movies", get(catalog::record::serve_movie_records))
        .route("/catalog/titles", get(catalog::titles::serve_titles))
        .route("/catalog/title/{id}", get(catalog::titles::serve_title))
        .route("/catalog/files", get(catalog::files::serve_files))
        .route("/catalog/file/{key}", get(catalog::files::serve_file))
        .route("/catalog/devices", get(catalog::devices::serve_devices))
        .route("/catalog/device/{box}", get(catalog::devices::serve_device))
        .route("/ondemand/rows", get(ondemand::rows))
        .route("/ondemand/row/{id}", get(ondemand::row))
        .route("/ondemand/search", get(ondemand::search))
        .route("/ondemand/title/{id}", get(ondemand::title))
        .route("/ondemand/versions/{id}", get(ondemand::versions))
        .route("/ondemand/play/{id}", get(ondemand::play))
        .route("/ondemand/played/{id}", post(ondemand::played))
        .route("/stremio/manifest.json", get(stremio::manifest))
        .route("/stremio/catalog/movie/{*rest}", get(stremio::catalog_row))
        .route("/stremio/meta/movie/{*rest}", get(stremio::meta))
        .route("/admin/", get(admin::index))
        .route("/admin/device-logs", get(admin::device_logs))
        .route("/admin/section/{id}", get(admin::section_log))
        .route("/admin/everything.zip", get(admin::everything))
        .route("/admin/device/{id}/{action}", post(admin::device_action))
        .route("/admin/new-code", post(admin::new_code))
        .fallback(|| async { hub::not_found() })
        .layer(middleware::from_fn_with_state(app.clone(), access::guard))
        .layer(middleware::from_fn(log_requests))
        .with_state(app)
}

async fn log_requests(req: Request, next: Next) -> Response {
    let start = Instant::now();
    let conn = conn_of(&req);
    let method = req.method().clone();
    let path = req.uri().path().to_string();
    let r = next.run(req).await;
    let took = std::time::Duration::from_millis(start.elapsed().as_millis() as u64);
    logf(&format!("{} {method} {path} {}", conn.peer, hub::go_duration(took)));
    r
}

fn flag(args: &[String], name: &str, env: &str, fallback: &str) -> String {
    let long = format!("--{name}");
    for (i, a) in args.iter().enumerate() {
        if a == &long
            && let Some(v) = args.get(i + 1)
        {
            return v.clone();
        }
        if let Some(v) = a.strip_prefix(&format!("{long}=")) {
            return v.to_string();
        }
    }
    std::env::var(env).ok().filter(|v| !v.is_empty()).unwrap_or_else(|| fallback.to_string())
}

#[tokio::main]
async fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.iter().any(|a| a == "--version") {
        println!("{VERSION}");
        return;
    }
    let paths = Paths {
        root: PathBuf::from(flag(&args, "root", "MEDIA_HUB_ROOT", "/share/media-hub")),
        share: PathBuf::from(flag(&args, "share", "MEDIA_HUB_SHARE", "/share")),
        ssl: PathBuf::from(flag(&args, "ssl", "MEDIA_HUB_SSL", "/ssl")),
        data: PathBuf::from(flag(&args, "data", "MEDIA_HUB_DATA", "/data")),
    };
    let port: u16 = flag(&args, "port", "PORT", "8765").parse().unwrap_or(8765);
    for dir in [paths.updates(), paths.music_updates(), paths.diagnostics()] {
        if let Err(e) = std::fs::create_dir_all(&dir) {
            logf(&format!("can't create {}: {e}", dir.display()));
            std::process::exit(1);
        }
    }
    eventlog::set_dir(paths.hub_log());
    let options = Options::read(&paths.data.join("options.json"));
    let hub: Shared = Arc::new(Hub::new(paths.clone(), options.clone(), VERSION));
    event!("hub_start", "version" => VERSION, "hdhomerun_option" => options.hdhomerun.as_str());

    tokio::spawn(apps::prune_daily(paths.diagnostics()));
    tokio::spawn(notify::watch_public_address(hub.clone()));
    tokio::spawn(memory::log_forever());

    let access = match Access::load(&paths.root) {
        Ok(a) => Arc::new(a),
        Err(e) => {
            logf(&format!("access: {e}"));
            std::process::exit(1);
        }
    };
    if !options.remote_address.is_empty() {
        logf(&format!("Away from home the app uses {} by itself once connected.", options.remote_address));
    }
    let (cert, key) = match access::load_certificate(&paths.tls()) {
        Ok(x) => x,
        Err(e) => {
            logf(&format!("certificate: {e}"));
            std::process::exit(1);
        }
    };
    let own = Arc::new(listen::CertFiles::new(cert, key, std::time::Duration::from_secs(3600)));
    let tls = tokio_rustls::TlsAcceptor::from(Arc::new(listen::server_config(own)));

    let music = music::Library::open(&paths.root);
    let app = App {
        hub: hub.clone(),
        access,
        boxes: Arc::new(apps::Boxes::default()),
        shares: Arc::new(share::Shares::default()),
        antenna: antenna::Antenna::new(&hub.options.hdhomerun, &hub),
        music: music.clone(),
        fetcher: music::fetch::Fetcher::new(&paths.root, &options.torbox_api_key, &options.nzbgeek_api_key, music),
        catalog: Arc::new(catalog::Catalog::new(&options.tmdb_api_key, &paths.catalog(), VERSION)),
        ondemand: Arc::new(ondemand::OnDemand::new(&options.stream_addon, &options.plays_to)),
        files: Arc::new(catalog::files::FileTrack::new(&paths.catalog())),
        devices: Arc::new(catalog::devices::DeviceTrack::new(&paths.catalog())),
    };
    tokio::spawn(app.antenna.clone().monitor());
    app.music.start();
    app.fetcher.start();
    app.files.clone().keep_written();
    app.devices.clone().keep_written();
    if app.catalog.on() {
        tokio::spawn(app.catalog.clone().keep_fresh());
        tokio::spawn(app.catalog.clone().keep_shows_fresh());
    }
    let router = router(app);

    let l = match listen::bind(port).await {
        Ok(l) => l,
        Err(e) => {
            logf(&format!("listen :{port}: {e}"));
            std::process::exit(1);
        }
    };
    logf(&format!("Media Hub listening on :{port} (HTTP and TLS)"));
    if options.https_port > 0 && !options.https_domain.is_empty() {
        listen::start_https(router.clone(), options.https_port, &paths.ssl, &options.https_domain).await;
    } else if options.https_port != 0 || !options.https_domain.is_empty() {
        logf(&format!(
            "https: an HTTPS listener needs both https_port and https_domain; one is missing, so only :{port} is served"
        ));
    }
    listen::serve_split(l, router, Some(tls)).await;
}
