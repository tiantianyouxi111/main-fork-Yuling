//! Android presentation endpoint for Folia's original Monet canvas. One TextureView worker
//! owns the surface, renderer, glyph caches and input queue for its entire lifetime.
use crate::{BridgeError, FoliaBridge, LibraryTrack, covers::CoverLookup};
use folia_core::{AudioFrame, Lyrics, Rgb, Theme};
use folia_visualizer::{
    Scene, SceneState, Stage, Style, Values,
    styles::{monet, nebbia},
};
use iced_core::{Font, Pixels, Point, Rectangle, Renderer as _, Size, mouse};
use iced_wgpu::graphics::{Shell, Viewport, geometry::Renderer as _};
use iced_widget::{
    canvas::{Event, Program},
    image::Handle,
};
use jni::{
    EnvUnowned,
    errors::ThrowRuntimeExAndDefault,
    objects::{JByteArray, JObject},
};
use ndk::native_window::NativeWindow;
use raw_window_handle::{DisplayHandle, HandleError, HasDisplayHandle, HasWindowHandle, WindowHandle};
use std::{
    cell::RefCell,
    sync::{
        Arc, Once,
        atomic::{AtomicBool, Ordering},
    },
    time::{Duration, Instant},
};

static PREFER_GLES_LYRICS: AtomicBool = AtomicBool::new(false);

/// 音频位置是按整块回调推进的（低端机 AAudio burst 常是 960–1920 帧，也就是 20–40 ms
/// 才跳一格）。直接拿它驱动动画，120/60 Hz 屏幕上就是"几帧不动、然后整块前进一格"。
/// 这里把它当被观测的信号：按墙钟外推成连续时间，小误差慢慢纠正，只有 seek 才重新对齐。
struct SmoothClock {
    /// 上一次对齐到的歌曲时间（秒）。
    anchor: f64,
    /// 对齐发生的时刻。
    at: Option<Instant>,
    /// 上一帧输出的时间，只许前进。
    out: f64,
}

impl Default for SmoothClock {
    fn default() -> Self {
        Self { anchor: 0., at: None, out: 0. }
    }
}

/// 超过这个误差就认为是 seek（或长时间欠载），直接对齐，不做外推。
const CLOCK_SNAP_SECS: f64 = 0.20;
/// 每帧把估计拉向真实音频位置的比例；60 Hz 下约 0.3 s 收敛，肉眼看不到回拉。
const CLOCK_DRIFT: f64 = 0.12;

impl SmoothClock {
    fn reset(&mut self, raw: f64, now: Instant) {
        self.anchor = raw;
        self.at = Some(now);
        self.out = raw;
    }

    fn step(&mut self, raw: f64, playing: bool, now: Instant) -> f64 {
        let Some(at) = self.at else {
            self.reset(raw, now);
            return raw;
        };
        if !playing {
            // 暂停：位置本身不动，直接交出去，别让外推把歌词拖着走。
            self.reset(raw, now);
            return raw;
        }
        let elapsed = now.saturating_duration_since(at).as_secs_f64();
        let predicted = self.anchor + elapsed;
        let error = raw - predicted;
        if error.abs() > CLOCK_SNAP_SECS {
            self.reset(raw, now);
            return raw;
        }
        self.anchor += error * CLOCK_DRIFT;
        let next = self.anchor + elapsed;
        if next > self.out || next > raw + CLOCK_SNAP_SECS {
            self.out = next;
        }
        self.out
    }
}

pub(crate) struct Input {
    pub token: u64,
    pub track: LibraryTrack,
    pub lyrics: Option<Arc<Lyrics>>,
    pub lyrics_failed: bool,
    pub position: f64,
    pub clock: Option<folia_player::PlaybackClock>,
}

/// 一帧音频电平，0..255，和 Web Audio 的 byte frequency data 同一量纲。
/// 糖果派对与烟花的律动都吃这一份数据。
#[derive(uniffi::Record, Clone, Copy, Debug, Default)]
pub struct AudioLevels {
    pub power: f64,
    pub bass: f64,
    pub low_mid: f64,
    pub mid: f64,
    pub vocal: f64,
    pub treble: f64,
    pub has_spectrum: bool,
}

impl AudioLevels {
    pub const SILENT: Self =
        Self { power: 0.0, bass: 0.0, low_mid: 0.0, mid: 0.0, vocal: 0.0, treble: 0.0, has_spectrum: false };
}

impl From<folia_core::AudioFrame> for AudioLevels {
    fn from(frame: folia_core::AudioFrame) -> Self {
        Self {
            power: frame.power as f64,
            bass: frame.bass as f64,
            low_mid: frame.low_mid as f64,
            mid: frame.mid as f64,
            vocal: frame.vocal as f64,
            treble: frame.treble as f64,
            has_spectrum: frame.has_spectrum,
        }
    }
}

static LEVELS_EPOCH: std::sync::OnceLock<Instant> = std::sync::OnceLock::new();

#[derive(uniffi::Record)]
pub struct MonetFilteredMask {
    pub width: u32,
    pub height: u32,
    pub left: i32,
    pub top: i32,
    pub pixels: Vec<u8>,
}

#[uniffi::export(callback_interface)]
pub trait MonetMaskFilter: Send + Sync {
    fn blur(&self, pixels: Vec<u8>, width: u32, height: u32, radius: f32) -> Option<MonetFilteredMask>;
}

/// FFT work follows demand from the visible spectrum. Neither the renderer nor the audio
/// callback waits for a transform; the playback command thread only publishes song changes.
struct Spectrum {
    jobs: std::sync::mpsc::SyncSender<(u64, folia_player::PlaybackClock)>,
    results: std::sync::mpsc::Receiver<(u64, AudioFrame)>,
    last: Option<(u64, Instant)>,
    frame: AudioFrame,
}
impl Spectrum {
    fn new() -> std::io::Result<Self> {
        let (jobs, requests) = std::sync::mpsc::sync_channel::<(u64, folia_player::PlaybackClock)>(1);
        let (replies, results) = std::sync::mpsc::channel();
        std::thread::Builder::new().name("Monet spectrum".into()).spawn(move || {
            let start = Instant::now();
            while let Ok((token, clock)) = requests.recv() {
                if replies.send((token, clock.spectrum(start.elapsed().as_secs_f64() * 1000.))).is_err() {
                    break;
                }
            }
        })?;
        Ok(Self { jobs, results, last: None, frame: AudioFrame::SILENT })
    }

    fn sample(&mut self, input: &Input) -> AudioFrame {
        let Some(clock) = &input.clock else { return AudioFrame::SILENT };
        if self.last.is_none_or(|(token, _)| token != input.token) {
            self.frame = AudioFrame::SILENT;
        }
        for (token, frame) in self.results.try_iter() {
            if token == input.token {
                self.frame = frame;
            }
        }
        if self.last.is_none_or(|(token, at)| token != input.token || at.elapsed() >= Duration::from_millis(16))
            && self.jobs.try_send((input.token, clock.clone())).is_ok()
        {
            self.last = Some((input.token, Instant::now()));
        }
        self.frame
    }
}

struct Window(NativeWindow);
impl HasWindowHandle for Window {
    fn window_handle(&self) -> Result<WindowHandle<'_>, HandleError> {
        self.0.window_handle()
    }
}
impl HasDisplayHandle for Window {
    fn display_handle(&self) -> Result<DisplayHandle<'_>, HandleError> {
        Ok(DisplayHandle::android())
    }
}

#[derive(uniffi::Record)]
pub struct MonetOptions {
    pub font_scale: f32,
    pub keyword_coloring: bool,
    pub rainbow_lyrics: bool,
    pub show_description: bool,
    pub square_portrait: bool,
    pub show_hanger: bool,
    pub show_spectrum: bool,
    pub line_spectrum: bool,
    pub use_custom: bool,
    pub portrait_path: String,
    pub portrait_offset: f32,
    /// 彩虹柱状频谱：柱状样式下每根柱一个色相。
    pub rainbow_bars: bool,
    pub custom_background: bool,
}

#[derive(uniffi::Record)]
pub struct NebbiaOptions {
    pub font_scale: f32,
    pub stroke_width: f32,
    pub write_speed: f32,
    pub mist: f32,
    pub refog: f32,
    pub bus_speed: f32,
    pub neon: f32,
    pub rain_hit: f32,
    pub finger_wipe: bool,
}

/// Immutable input for SalamPlayer's row builder. Offsets count Unicode code points.
#[derive(uniffi::Record)]
pub struct MonetTickerLine {
    pub text: String,
    pub translation: Option<String>,
    pub start_ms: i64,
    /// 最后一个词的结束时刻：滚动歌词按它决定「这一句唱完了」。
    pub end_ms: i64,
    /// 解析器给这一句的时长（一般到下一句开头）：WebView 样式靠它铺开没有词级时间的长句。
    pub line_end_ms: i64,
    pub word_times: Vec<i64>,
    pub word_ends: Vec<i32>,
    /// 每个词自己的结束时刻（与 `word_times` 等长）：长音按真实时长走，rap 不被下一词拖慢。
    pub word_end_times_ms: Vec<i64>,
}

fn ticker_line(line: &folia_core::Line) -> MonetTickerLine {
    let words: Vec<(String, f64, f64)> =
        line.words.iter().map(|word| (word.text.clone(), word.start, word.end)).collect();
    let rows = crate::lyric_rows::cover(&line.text, line.start, line.end, &words);
    MonetTickerLine {
        text: line.text.clone(),
        translation: line.translation.clone(),
        start_ms: (line.start * 1000.).round() as i64,
        end_ms: rows.word_end_ms,
        line_end_ms: rows.line_end_ms,
        word_times: rows.times,
        word_ends: rows.ends,
        word_end_times_ms: rows.end_times,
    }
}

struct Poster {
    surface: wgpu::Surface<'static>,
    config: wgpu::SurfaceConfiguration,
    supports_alpha: bool,
    transparent: bool,
    session: Option<(Arc<FoliaBridge>, i64, String, String)>,
    filter: Option<monet::MaskFilter>,
    spectrum: Spectrum,
    device: wgpu::Device,
    renderer: iced_wgpu::Renderer,
    state: SceneState,
    style: Style,
    token: Option<u64>,
    ticker_lyrics: Option<Arc<Lyrics>>,
    ticker_bounds: Option<[f32; 6]>,
    tuning: Values,
    style_font_scale: f32,
    nebbia_tuning: Values,
    nebbia_font_scale: f32,
    nebbia_energy: nebbia::RainEnergy,
    portrait: Option<Handle>,
    custom: Option<(String, Handle)>,
    /// 彩虹歌词。
    rainbow: bool,
    /// 彩虹柱状频谱。
    rainbow_bars: bool,
    pending_offset: Option<f32>,
    mobile_insets: [f32; 4],
    retry_cover: Option<Instant>,
    presented: Option<(u64, usize, u64, u32, u32, u32, bool, &'static str)>,
    first_frame_logged: bool,
    // Kotlin 在莫奈画布下面垫了自定义背景图/视频时把纸色清成全透明，
    // 让 TextureView 只画歌词墨迹，底层素材透上来。
    transparent_paper: bool,
    /// 歌词页自定义背景（图片或视频最新一帧）；由 Kotlin 逐帧推进来，作为画布最底层的几何。
    backdrop: Option<Handle>,
    events: Vec<(Event, Point)>,
    /// 连续化的播放时钟：动画吃它，缓存 key 仍按真实位置判重。
    clock: SmoothClock,
}
thread_local! {
    #[allow(clippy::missing_const_for_thread_local)]
    static POSTER: RefCell<Option<Poster>> = const { RefCell::new(None) };
}

impl Poster {
    async fn new(window: NativeWindow, width: u32, height: u32) -> Result<Self, Box<dyn std::error::Error>> {
        let prefer_gl = PREFER_GLES_LYRICS.load(Ordering::Relaxed);
        let order = if prefer_gl {
            [wgpu::Backends::GL, wgpu::Backends::VULKAN]
        } else {
            [wgpu::Backends::VULKAN, wgpu::Backends::GL]
        };
        let mut last_err: Option<Box<dyn std::error::Error>> = None;
        let mut chosen: Option<(wgpu::Surface<'static>, wgpu::Adapter)> = None;
        for backends in order {
            let instance = wgpu::Instance::new(&wgpu::InstanceDescriptor { backends, ..Default::default() });
            match instance.create_surface(Window(window.clone())) {
                Ok(surface) => {
                    match instance
                        .request_adapter(&wgpu::RequestAdapterOptions {
                            compatible_surface: Some(&surface),
                            ..Default::default()
                        })
                        .await
                    {
                        Ok(adapter) => {
                            chosen = Some((surface, adapter));
                            break;
                        }
                        Err(err) => {
                            tracing::warn!(?backends, %err, "wgpu adapter unavailable, trying fallback");
                            last_err = Some(Box::new(err));
                        }
                    }
                }
                Err(err) => {
                    tracing::warn!(?backends, %err, "wgpu surface creation failed, trying fallback");
                    last_err = Some(Box::new(err));
                }
            }
        }
        let (surface, adapter) = chosen.ok_or_else(|| last_err.unwrap_or_else(|| "no wgpu adapter".into()))?;
        let info = adapter.get_info();
        let limits =
            wgpu::Limits::downlevel_defaults().using_resolution(adapter.limits()).using_alignment(adapter.limits());
        tracing::info!(adapter = %info.name, backend = ?info.backend, width, height, "wgpu adapter selected");
        let (device, queue) =
            adapter.request_device(&wgpu::DeviceDescriptor { required_limits: limits, ..Default::default() }).await?;
        device.on_uncaptured_error(Arc::new(|error| {
            tracing::error!(%error, "wgpu uncaptured error");
        }));
        let max_dim = device.limits().max_texture_dimension_2d.max(1);
        let init_w = width.clamp(1, max_dim);
        let init_h = height.clamp(1, max_dim);
        let mut config = surface.get_default_config(&adapter, init_w, init_h).ok_or("missing surface format")?;
        let capabilities = surface.get_capabilities(&adapter);
        if let Some(format) = capabilities.formats.iter().copied().find(|f| !f.is_srgb()) {
            config.format = format;
        }
        let alpha_mode = if capabilities.alpha_modes.contains(&wgpu::CompositeAlphaMode::PreMultiplied) {
            wgpu::CompositeAlphaMode::PreMultiplied
        } else if capabilities.alpha_modes.contains(&wgpu::CompositeAlphaMode::Inherit) {
            wgpu::CompositeAlphaMode::Inherit
        } else if capabilities.alpha_modes.contains(&wgpu::CompositeAlphaMode::PostMultiplied) {
            wgpu::CompositeAlphaMode::PostMultiplied
        } else {
            wgpu::CompositeAlphaMode::Opaque
        };
        let supports_alpha = alpha_mode != wgpu::CompositeAlphaMode::Opaque;
        config.alpha_mode = alpha_mode;
        config.view_formats.clear();
        tracing::info!(format = ?config.format, ?alpha_mode, supports_alpha, width = init_w, height = init_h, "wgpu surface configuring");
        surface.configure(&device, &config);
        static FONTS: Once = Once::new();
        FONTS.call_once(|| {
            if let Ok(mut system) = iced_wgpu::graphics::text::font_system().write() {
                let db = system.raw().db_mut();
                db.load_fonts_dir("/system/fonts");
                db.load_fonts_dir("/product/fonts");
                db.set_sans_serif_family("Roboto");
            }
        });
        tracing::info!("wgpu engine initializing");
        let engine = iced_wgpu::Engine::new(&adapter, device.clone(), queue, config.format, None, Shell::headless());
        tracing::info!("wgpu engine ready");
        Ok(Self {
            surface,
            config,
            supports_alpha,
            transparent: false,
            session: None,
            filter: None,
            spectrum: Spectrum::new()?,
            device,
            renderer: iced_wgpu::Renderer::new(engine, Font::DEFAULT, Pixels(16.)),
            state: SceneState::default(),
            style: Style::Monet,
            token: None,
            ticker_lyrics: None,
            ticker_bounds: None,
            tuning: Values::default(),
            style_font_scale: 1.12,
            nebbia_tuning: Values::default(),
            nebbia_font_scale: 1.,
            nebbia_energy: nebbia::RainEnergy::default(),
            portrait: None,
            custom: None,
            rainbow: false,
            rainbow_bars: false,
            pending_offset: None,
            mobile_insets: [0.; 4],
            retry_cover: None,
            presented: None,
            first_frame_logged: false,
            transparent_paper: false,
            backdrop: None,
            events: Vec::new(),
            clock: SmoothClock::default(),
        })
    }

    fn frame(&mut self, app: &FoliaBridge, input: &Input, viewport: Viewport, dark: bool) -> Result<i32, BridgeError> {
        if self.token != Some(input.token) {
            self.token = Some(input.token);
            self.state = SceneState::default();
            self.portrait = None;
            self.retry_cover = Some(Instant::now());
            self.events.clear();
        }
        let Some(lyrics) = &input.lyrics else {
            self.events.clear();
            return Ok(if input.lyrics_failed { 5 } else { 0 });
        };
        let size = viewport.logical_size();
        let track = &input.track;
        let playing = input.clock.as_ref().is_some_and(folia_player::PlaybackClock::is_playing);
        // 音频位置是按整块回调跳的，先变成连续时间再交给动画（seek 会立刻重新对齐）。
        let raw = input.clock.as_ref().map_or(input.position, |clock| clock.position());
        let time = self.clock.step(raw, playing, Instant::now());
        let physical = viewport.physical_size();
        let is_nebbia = self.style == Style::Nebbia;
        let key = (
            input.token,
            Arc::as_ptr(lyrics) as usize,
            time.to_bits(),
            physical.width,
            physical.height,
            viewport.scale_factor().to_bits(),
            dark,
            self.style.id(),
        );
        let status = if lyrics.lines.is_empty() { 2 } else { 1 };
        if is_nebbia {
            self.events.clear();
            if !playing && self.presented == Some(key) && nebbia::glyphs_settled(lyrics) {
                return Ok(status | 64);
            }
            let audio = if playing { self.spectrum.sample(input) } else { AudioFrame::SILENT };
            let energy = self.nebbia_energy.step(audio.vocal);
            let theme = Theme::MIDNIGHT;
            let pass = nebbia::frame_with_insets(
                lyrics,
                time,
                size,
                &theme,
                self.nebbia_font_scale,
                &self.nebbia_tuning,
                energy,
                self.mobile_insets,
            );
            if (physical.width, physical.height) != (self.config.width, self.config.height) {
                self.config.width = physical.width;
                self.config.height = physical.height;
                self.surface.configure(&self.device, &self.config);
            }
            let output = match self.surface.get_current_texture() {
                Ok(frame) => frame,
                Err(wgpu::SurfaceError::Outdated | wgpu::SurfaceError::Lost) => {
                    self.surface.configure(&self.device, &self.config);
                    return Ok(4);
                }
                Err(wgpu::SurfaceError::Timeout) => return Ok(4),
                Err(error) => return Err(BridgeError::Playback { reason: error.to_string() }),
            };
            let bounds = Rectangle::with_size(size);
            self.renderer.reset(bounds);
            iced_wgpu::primitive::Renderer::draw_primitive(&mut self.renderer, bounds, pass);
            self.renderer.present(
                None,
                self.config.format,
                &output.texture.create_view(&Default::default()),
                &viewport,
            );
            output.present();
            self.presented = Some(key);
            return Ok(status);
        }
        if matches!(self.style, Style::Cadenza | Style::Diorama) {
            if !playing && self.presented == Some(key) && self.ticker_lyrics.is_none() && self.ticker_bounds.is_none() {
                return Ok(status | 64);
            }
            let audio = if playing { self.spectrum.sample(input) } else { AudioFrame::SILENT };
            let theme =
                if dark { Theme::MIDNIGHT } else { Theme { background: Rgb::hex(0xf9f7f3), ..Theme::DAYLIGHT } };
            let appearance = folia_visualizer::MonetAppearance {
                shell_capsule: false,
                native_ticker: false,
                mobile_insets: self.mobile_insets,
                ..Default::default()
            };
            let scene = Scene {
                monet: &appearance,
                style: self.style,
                time,
                lyrics,
                theme: &theme,
                audio: &audio,
                title: std::borrow::Cow::Borrowed(&track.title),
                artist: std::borrow::Cow::Borrowed(&track.artist),
                album: std::borrow::Cow::Borrowed(&track.album),
                seed: &track.online_id,
                font_scale: self.style_font_scale,
                stage: None,
                preview: false,
                backdrop: false,
                backdrop_image: None,
                transparent: self.transparent && self.supports_alpha,
                portrait: None,
                tuning: std::borrow::Cow::Borrowed(&self.tuning),
            };
            let stage = Stage::<monet::Event>::new(scene);
            let bounds = Rectangle::with_size(size);
            let tick = Event::Window(iced_core::window::Event::RedrawRequested(Instant::now()));
            stage.update(&mut self.state, &tick, bounds, mouse::Cursor::Unavailable);
            let physical = viewport.physical_size();
            if (physical.width, physical.height) != (self.config.width, self.config.height) {
                self.config.width = physical.width;
                self.config.height = physical.height;
                self.surface.configure(&self.device, &self.config);
            }
            let output = match self.surface.get_current_texture() {
                Ok(frame) => frame,
                Err(wgpu::SurfaceError::Outdated | wgpu::SurfaceError::Lost) => {
                    self.surface.configure(&self.device, &self.config);
                    return Ok(4);
                }
                Err(wgpu::SurfaceError::Timeout) => return Ok(4),
                Err(error) => return Err(BridgeError::Playback { reason: error.to_string() }),
            };
            self.renderer.reset(bounds);
            for geometry in
                stage.draw(&self.state, &self.renderer, &iced_core::Theme::Light, bounds, mouse::Cursor::Unavailable)
            {
                self.renderer.draw_geometry(geometry);
            }
            // The Rust lyric canvas covers the full frame; skip the extra full-screen grain shader
            // pass on low-end tablets and just clear to the theme background. With a custom
            // photo/video behind the canvas, clear to transparent so the background shows through.
            let clear = if self.transparent && self.supports_alpha {
                folia_visualizer::color(Rgb::hex(0x000000), 0.)
            } else {
                folia_visualizer::color(theme.background, 1.)
            };
            self.renderer.present(
                Some(clear),
                self.config.format,
                &output.texture.create_view(&Default::default()),
                &viewport,
            );
            output.present();
            self.presented = Some(key);
            let mut changes = 0;
            if self.ticker_lyrics.take().is_some() {
                changes |= 16;
            }
            if self.ticker_bounds.take().is_some() {
                changes |= 32;
            }
            return Ok(changes | status);
        }
        if self.custom.is_none() && size.width >= 768. && self.retry_cover.is_some_and(|retry| retry <= Instant::now())
        {
            match app.covers.playback(track.path.clone(), track.cover_url.clone()) {
                CoverLookup::Ready { bytes } => {
                    self.portrait = Some(Handle::from_bytes(bytes));
                    self.presented = None;
                    self.retry_cover = None;
                }
                CoverLookup::Missing => self.retry_cover = None,
                CoverLookup::Pending => self.retry_cover = Some(Instant::now() + Duration::from_millis(250)),
            }
        }
        let theme = if dark { Theme::MIDNIGHT } else { Theme { background: Rgb::hex(0xf9f7f3), ..Theme::DAYLIGHT } };
        let appearance = folia_visualizer::MonetAppearance {
            shell_capsule: true,
            native_ticker: true,
            mobile_insets: self.mobile_insets,
            rainbow: self.rainbow,
            rainbow_bars: self.rainbow_bars,
            ..Default::default()
        };
        let spectrum = self.tuning.flag(monet::manifest(), "showAudioVisualization");
        let active_spectrum = spectrum && playing;
        if !active_spectrum
            && self.presented == Some(key)
            && self.events.is_empty()
            && self.pending_offset.is_none()
            && !self.state.monet_needs_frame()
        {
            return Ok(status | 64);
        }
        let audio = if active_spectrum { self.spectrum.sample(input) } else { AudioFrame::SILENT };
        let stage = Stage::<monet::Event>::new(Scene {
            monet: &appearance,
            style: Style::Monet,
            time,
            lyrics,
            theme: &theme,
            audio: &audio,
            title: std::borrow::Cow::Borrowed(&track.title),
            artist: std::borrow::Cow::Borrowed(&track.artist),
            album: std::borrow::Cow::Borrowed(&track.album),
            seed: &track.online_id,
            font_scale: 1.,
            stage: None,
            preview: false,
            backdrop: false,
            transparent: self.transparent && self.supports_alpha,
            portrait: self.custom.as_ref().map(|(_, h)| h.clone()).or_else(|| self.portrait.clone()),
            backdrop_image: self.backdrop.clone(),
            tuning: std::borrow::Cow::Borrowed(&self.tuning),
        });
        let bounds = Rectangle::with_size(size);
        let tick = Event::Window(iced_core::window::Event::RedrawRequested(Instant::now()));
        stage.update(&mut self.state, &tick, bounds, mouse::Cursor::Unavailable);
        for (event, at) in self.events.drain(..) {
            if let Some(msg) = stage
                .update(&mut self.state, &event, bounds, mouse::Cursor::Available(at))
                .and_then(|a| a.into_inner().0)
            {
                match msg {
                    monet::Event::Seek(time) => app.playback.seek(time)?,
                    monet::Event::Portrait(offset) => {
                        self.pending_offset = Some(offset.0);
                    }
                }
            }
        }
        let physical = viewport.physical_size();
        if (physical.width, physical.height) != (self.config.width, self.config.height) {
            self.config.width = physical.width;
            self.config.height = physical.height;
            self.surface.configure(&self.device, &self.config);
        }
        let log_first = !self.first_frame_logged;
        if log_first {
            tracing::info!("monet first frame acquiring surface texture");
        }
        let output = match self.surface.get_current_texture() {
            Ok(frame) => frame,
            Err(wgpu::SurfaceError::Outdated | wgpu::SurfaceError::Lost) => {
                self.surface.configure(&self.device, &self.config);
                return Ok(4);
            }
            Err(wgpu::SurfaceError::Timeout) => return Ok(4),
            Err(error) => return Err(BridgeError::Playback { reason: error.to_string() }),
        };
        self.renderer.reset(bounds);
        if let Some(filter) = &self.filter {
            self.state.begin_monet_rail(viewport.scale_factor(), filter.clone());
        }
        for geometry in
            stage.draw(&self.state, &self.renderer, &iced_core::Theme::Light, bounds, mouse::Cursor::Unavailable)
        {
            self.renderer.draw_geometry(geometry);
        }
        if let Some(rail) = self.state.take_monet_rail() {
            iced_wgpu::primitive::Renderer::draw_primitive(&mut self.renderer, bounds, rail);
        }
        // 莫奈纸面要干净：不再叠 atmosphere（grain 在浅色纸上会显成一层砂和细划痕）。
        if log_first {
            tracing::info!("monet first frame presenting");
        }
        let transparent = (self.transparent && self.supports_alpha) || self.transparent_paper;
        let clear = if transparent {
            folia_visualizer::color(theme.background, 0.)
        } else {
            folia_visualizer::color(theme.background, 1.)
        };
        self.renderer.present(
            Some(clear),
            self.config.format,
            &output.texture.create_view(&Default::default()),
            &viewport,
        );
        output.present();
        if log_first {
            self.first_frame_logged = true;
            tracing::info!("monet first frame presented");
        }
        self.presented = Some(key);
        if let Some(x) = self.pending_offset {
            self.tuning.set_number(monet::manifest(), "portraitOffsetX", x);
        }
        // Low byte is the frame status. The upper bytes publish a completed hanger drag once.
        let offset = self.pending_offset.take().map_or(0, |x| (1 + (-x).round().clamp(0., 150.) as i32) << 8);
        let mut changes = 0;
        if self.ticker_lyrics.as_ref().is_none_or(|last| !Arc::ptr_eq(last, lyrics)) {
            self.ticker_lyrics = Some(Arc::clone(lyrics));
            changes |= 16;
        }
        let bounds = self.state.monet_ticker_bounds().map(|b| b.map(|v| v * viewport.scale_factor()));
        if self.ticker_bounds != bounds {
            self.ticker_bounds = bounds;
            changes |= 32;
        }
        Ok(offset | changes | status)
    }
}

#[uniffi::export]
impl FoliaBridge {
    pub fn monet_landscape_layout(
        &self,
        width: f32,
        height: f32,
        left: f32,
        top: f32,
        right: f32,
        bottom: f32,
    ) -> Vec<f32> {
        folia_visualizer::mobile_layout::landscape(width, height, [left, top, right, bottom], 1.).packed()
    }
    pub fn monet_ticker_lines(&self) -> Vec<MonetTickerLine> {
        POSTER.with_borrow(|p| {
            p.as_ref()
                .and_then(|p| p.ticker_lyrics.as_ref())
                .map_or_else(Vec::new, |song| song.lines.iter().map(ticker_line).collect())
        })
    }

    /// 当前这一刻的音频电平（5 段 + 总功率）。WebView 歌词样式每 50ms 读一次。
    pub fn audio_levels(&self) -> AudioLevels {
        let Some(input) = self.playback.monet_input() else { return AudioLevels::SILENT };
        let Some(clock) = input.clock.as_ref() else { return AudioLevels::SILENT };
        let epoch = LEVELS_EPOCH.get_or_init(Instant::now);
        AudioLevels::from(clock.spectrum(epoch.elapsed().as_secs_f64() * 1000.))
    }

    /// 当前歌词属于哪一首曲子。糖心派对靠它判断切歌后读到的是不是新歌的词。
    pub fn current_lyrics_track_id(&self) -> Option<i64> {
        self.playback.monet_input().map(|input| input.track.id)
    }

    pub fn current_lyrics_lines(&self) -> Vec<MonetTickerLine> {
        let Some(input) = self.playback.monet_input() else { return Vec::new() };
        let Some(lyrics) = input.lyrics.as_ref() else { return Vec::new() };
        lyrics.lines.iter().map(ticker_line).collect()
    }

    pub fn monet_ticker_bounds(&self) -> Vec<f32> {
        POSTER.with_borrow(|p| p.as_ref().and_then(|p| p.ticker_bounds).map_or_else(Vec::new, |b| b.to_vec()))
    }

    pub fn install_monet_mask_filter(&self, filter: Box<dyn MonetMaskFilter>) {
        POSTER.with_borrow_mut(|p| {
            if let Some(p) = p {
                p.presented = None;
                p.filter = Some(Arc::new(move |pixels, w, h, radius| {
                    let mask = filter.blur(pixels, w, h, radius)?;
                    Some(monet::FilteredMask {
                        pixels: mask.pixels,
                        width: mask.width,
                        height: mask.height,
                        left: mask.left,
                        top: mask.top,
                    })
                }));
            }
        });
    }

    pub fn configure_monet(&self, options: MonetOptions) {
        POSTER.with_borrow_mut(|p| {
            let Some(p) = p else { return };
            p.presented = None;
            p.transparent = options.custom_background;
            p.style_font_scale = options.font_scale.clamp(0.55, 1.7);
            let m = monet::manifest();
            p.tuning.set_number(m, "fontScale", options.font_scale);
            p.tuning.set_number(m, "portraitOffsetX", options.portrait_offset);
            for (key, value) in [
                ("keywordColoringEnabled", options.keyword_coloring),
                ("rainbowLyrics", options.rainbow_lyrics),
                ("showDescription", options.show_description),
                ("showPortraitDragHanger", options.show_hanger),
                ("showAudioVisualization", options.show_spectrum),
            ] {
                p.tuning.set_flag(m, key, value);
            }
            p.tuning.set_choice(m, "audioStyle", if options.line_spectrum { "line" } else { "bar" });
            p.rainbow = options.rainbow_lyrics;
            p.rainbow_bars = options.rainbow_bars;
            p.tuning.set_choice(m, "portraitStyle", if options.square_portrait { "square" } else { "rectangular" });
            let path = options.portrait_path;
            p.tuning.set_path(m, "portraitPath", (!path.is_empty()).then_some(path.as_str()));
            let custom = options.use_custom && !path.is_empty();
            p.tuning.set_choice(m, "portraitSource", if custom { "custom" } else { "cover" });
            if !custom {
                p.custom = None;
            } else if p.custom.as_ref().is_none_or(|(current, _)| current != &path) {
                let image = Handle::from_path(&path);
                p.custom = Some((path, image));
            }
        });
    }

    pub fn set_lyrics_style(&self, style: String) {
        let next = match style.to_ascii_lowercase().as_str() {
            "nebbia" => Style::Nebbia,
            "cadenza" | "cadenze" => Style::Cadenza,
            "diorama" => Style::Diorama,
            _ => Style::Monet,
        };
        POSTER.with_borrow_mut(|p| {
            let Some(p) = p else { return };
            if p.style != next {
                p.style = next;
                p.presented = None;
            }
        });
    }

    pub fn configure_nebbia(&self, options: NebbiaOptions) {
        POSTER.with_borrow_mut(|p| {
            let Some(p) = p else { return };
            p.presented = None;
            p.nebbia_font_scale = options.font_scale.clamp(0.6, 1.6);
            let m = nebbia::manifest();
            p.nebbia_tuning.set_number(m, "strokeWidth", options.stroke_width);
            p.nebbia_tuning.set_number(m, "writeSpeed", options.write_speed);
            p.nebbia_tuning.set_number(m, "mist", options.mist);
            p.nebbia_tuning.set_number(m, "refog", options.refog);
            p.nebbia_tuning.set_number(m, "busSpeed", options.bus_speed);
            p.nebbia_tuning.set_number(m, "neon", options.neon);
            p.nebbia_tuning.set_number(m, "rainHit", options.rain_hit);
            let _ = p.nebbia_tuning.toggle_member(m, "fade", "fog", true);
            let _ = p.nebbia_tuning.toggle_member(m, "fade", "fingers", options.finger_wipe);
        });
    }

    pub fn set_prefer_gles_lyrics(&self, prefer: bool) {
        PREFER_GLES_LYRICS.store(prefer, Ordering::Relaxed);
    }

    pub fn install_nebbia_strokes(&self, bytes: Vec<u8>) {
        if let Err(error) = nebbia::install_strokes_bytes(&bytes) {
            tracing::warn!(%error, "could not install nebbia strokes");
            return;
        }
        POSTER.with_borrow_mut(|p| {
            if let Some(p) = p {
                p.presented = None;
            }
        });
    }

    /// Bind string identities once on the owning render thread. Vsync uses a primitive JNI call.
    pub fn select_monet(self: Arc<Self>, track_id: i64, provider: String, online_id: String) {
        self.playback.request_lyrics(track_id, provider.clone(), online_id.clone(), false);
        POSTER.with_borrow_mut(|poster| {
            if let Some(p) = poster {
                p.ticker_lyrics = None;
                p.ticker_bounds = None;
                p.presented = None;
                p.session = Some((self, track_id, provider, online_id));
            }
        });
    }

    pub fn retry_monet_lyrics(&self, track_id: i64, provider: String, online_id: String) {
        self.playback.request_lyrics(track_id, provider, online_id, true);
    }
}

impl Poster {
    fn tick(&mut self, width: i32, height: i32, density: f32, dark: bool) -> Result<i32, BridgeError> {
        let viewport =
            Viewport::with_physical_size(Size::new(width.max(1) as u32, height.max(1) as u32), density.max(0.1));
        let Some((app, track_id, provider, online_id)) = &self.session else { return Ok(0) };
        let Some(input) = app.playback.monet_input() else { return Ok(0) };
        if input.track.id != *track_id || input.track.provider != *provider || input.track.online_id != *online_id {
            return Ok(0);
        }
        let app = app.clone();
        self.frame(&app, &input, viewport, dark)
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_top_izuna_yuling_MonetView_drawFrame(
    _: EnvUnowned,
    _: JObject,
    width: i32,
    height: i32,
    density: f32,
    dark: u8,
    left: f32,
    top: f32,
    right: f32,
    bottom: f32,
) -> i32 {
    POSTER.with_borrow_mut(|p| {
        p.as_mut().map_or(3, |p| {
            let insets = [left, top, right, bottom];
            // 安全区/输入法动画期间 inset 是连续变化的浮点，逐字节比较几乎每帧都不等，
            // 一不等就把 presented 清掉、整页重画。量化到 1/100 dp 再比。
            let quantized = insets.map(|v| (v * 100.0).round() / 100.0);
            if p.mobile_insets != quantized {
                p.mobile_insets = quantized;
                p.presented = None;
            }
            p.tick(width, height, density, dark != 0).unwrap_or_else(|error| {
                tracing::error!(%error, "Monet frame");
                3
            })
        })
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_top_izuna_yuling_MonetView_attach(
    env: EnvUnowned,
    _: JObject,
    surface: JObject,
    width: i32,
    height: i32,
) -> u8 {
    // ANativeWindow_fromSurface takes its own reference, released by Window after the wgpu surface.
    let Some(window) = (unsafe { NativeWindow::from_surface(env.as_raw().cast(), surface.as_raw().cast()) }) else {
        return 0;
    };
    let w = width.max(1) as u32;
    let h = height.max(1) as u32;
    let poster = tokio::runtime::Builder::new_current_thread()
        .build()
        .ok()
        .and_then(|rt| rt.block_on(Poster::new(window, w, h)).map_err(|e| tracing::error!(%e, "Monet surface")).ok());
    let ready = poster.is_some();
    POSTER.set(poster);
    ready.into()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_top_izuna_yuling_MonetView_detach(_: EnvUnowned, _: JObject) {
    POSTER.set(None);
}

/// Kotlin 推进来的一帧背景（RGBA，已是裁好比例、磨好的砂）。宽高给 0 表示清掉背景。
#[unsafe(no_mangle)]
pub extern "system" fn Java_top_izuna_yuling_MonetView_setBackdropPixels<'local>(
    mut env: EnvUnowned<'local>,
    _: JObject<'local>,
    width: i32,
    height: i32,
    pixels: JByteArray<'local>,
) {
    env.with_env(|env| -> Result<(), jni::errors::Error> {
        let picture = if width > 0 && height > 0 {
            let bytes = env.convert_byte_array(&pixels)?;
            if bytes.is_empty() {
                None
            } else {
                Some(Handle::from_rgba(width as u32, height as u32, bytes))
            }
        } else {
            None
        };
        POSTER.with_borrow_mut(|p| {
            if let Some(p) = p {
                p.backdrop = picture;
                // 新的一帧必须重画，暂停时也不能被 presented 判等跳过。
                p.presented = None;
            }
        });
        Ok(())
    })
    .resolve::<ThrowRuntimeExAndDefault>();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_top_izuna_yuling_MonetView_transparentPaper(
    _: EnvUnowned,
    _: JObject,
    transparent: u8,
) {
    POSTER.with_borrow_mut(|p| {
        if let Some(p) = p {
            let on = transparent != 0;
            if p.transparent_paper != on {
                p.transparent_paper = on;
                // 纸色变了必须重画一帧，否则暂停时会被 presented 判等跳过。
                p.presented = None;
            }
        }
    });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_top_izuna_yuling_MonetView_pointer(
    _: EnvUnowned,
    _: JObject,
    kind: i32,
    x: f32,
    y: f32,
    delta: f32,
) {
    let at = Point::new(x, y);
    let event = match kind {
        0 => mouse::Event::ButtonPressed(mouse::Button::Left),
        1 => mouse::Event::ButtonReleased(mouse::Button::Left),
        2 => mouse::Event::CursorMoved { position: at },
        3 => mouse::Event::WheelScrolled { delta: mouse::ScrollDelta::Pixels { x: 0., y: delta } },
        _ => return,
    };
    POSTER.with_borrow_mut(|p| {
        if let Some(p) = p {
            p.events.push((Event::Mouse(event), at));
        }
    });
}
