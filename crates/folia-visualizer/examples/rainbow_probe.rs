// Offscreen probe: renders the Monet lyric rail once with rainbow off and once with rainbow on,
// then dumps both frames as binary PPM so the colours can be eyeballed / measured on the host.
#![allow(clippy::print_stdout)]
use folia_core::{AudioFrame, Line, Lyrics, Theme, Word};
use folia_visualizer::{MonetAppearance, Scene, SceneState, Stage, Style, Values, styles::monet};
use iced_core::{Font, Pixels, Rectangle, Renderer as _, Size, mouse};
use iced_wgpu::{
    graphics::{Shell, Viewport, geometry::Renderer as _},
    primitive::Renderer as _,
};
use iced_widget::canvas::Program as _;
use std::fs::File;
use std::io::Write;

fn lyrics() -> Lyrics {
    let rows: [(&str, [&str; 4]); 5] = [
        ("满带理想的我曾经多冲动", ["满带理想的", "我曾经", "多冲动", ""]),
        ("屡怨与她相爱难有自由", ["屡怨与她", "相爱", "难有自由", ""]),
        ("愿你此刻可会知", ["愿你此刻", "可会知", "", ""]),
        ("是我衷心的说声", ["是我衷心的", "说声", "", ""]),
        ("喜欢你", ["喜欢你", "", "", ""]),
    ];
    let lines = rows
        .iter()
        .enumerate()
        .map(|(i, (text, words))| {
            let start = 10.0 + i as f64 * 4.0;
            let parts: Vec<Word> = words
                .iter()
                .filter(|w| !w.is_empty())
                .enumerate()
                .map(|(j, text)| Word {
                    text: (*text).to_owned(),
                    start: start + j as f64 * 0.9,
                    end: start + (j + 1) as f64 * 0.9,
                })
                .collect();
            Line {
                start,
                end: start + 4.0,
                text: (*text).to_owned(),
                words: parts,
                translation: None,
                ..Default::default()
            }
        })
        .collect();
    Lyrics { lines, word_timed: true, ..Default::default() }
}

async fn render(rainbow: bool, dark: bool, path: &str) -> Result<(), Box<dyn std::error::Error>> {
    let instance = wgpu::Instance::new(&Default::default());
    let adapter = instance.request_adapter(&Default::default()).await?;
    let (dev, queue) = adapter.request_device(&Default::default()).await?;
    let format = wgpu::TextureFormat::Bgra8Unorm;
    let size = Size::new(1152, 1500);
    let viewport = Viewport::with_physical_size(size, 3.);
    let bounds = Rectangle::with_size(viewport.logical_size());
    let target = dev.create_texture(&wgpu::TextureDescriptor {
        label: None,
        size: wgpu::Extent3d { width: size.width, height: size.height, depth_or_array_layers: 1 },
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_SRC,
        view_formats: &[],
    });
    let view = target.create_view(&Default::default());
    let engine = iced_wgpu::Engine::new(&adapter, dev.clone(), queue.clone(), format, None, Shell::headless());
    let mut renderer = iced_wgpu::Renderer::new(engine, Font::DEFAULT, Pixels(16.));
    let mut state = SceneState::default();
    let lyrics = lyrics();
    let appearance =
        MonetAppearance { shell_capsule: true, native_ticker: true, rainbow, rainbow_bars: rainbow, ..Default::default() };
    let filter: monet::MaskFilter = std::sync::Arc::new(|_, _, _, _| None);
    let tuning = Values::default();
    // 第二句唱到一半：既有唱过的字，也有没唱到的字。
    let time = 15.5;
    let audio = AudioFrame::breath(time * 1000.);
    let theme = if dark { Theme::MIDNIGHT } else { Theme::DAYLIGHT };
    let stage = Stage::<monet::Event>::new(Scene {
        monet: &appearance,
        style: Style::Monet,
        lyrics: &lyrics,
        time,
        theme: &theme,
        font_scale: 1.,
        seed: "",
        stage: None,
        tuning: std::borrow::Cow::Borrowed(&tuning),
        backdrop: false,
        title: "喜欢你".into(),
        artist: "G.E.M.".into(),
        album: "Album".into(),
        portrait: None,
        backdrop_image: None,
        preview: false,
        audio: &audio,
    });
    renderer.reset(bounds);
    state.begin_monet_rail(3., filter.clone());
    for geometry in stage.draw(&state, &renderer, &iced_core::Theme::Light, bounds, mouse::Cursor::Unavailable) {
        renderer.draw_geometry(geometry);
    }
    if let Some(rail) = state.take_monet_rail() {
        renderer.draw_primitive(bounds, rail);
    }
    let submission = renderer.present(
        Some(folia_visualizer::color(theme.background, 1.)),
        format,
        &view,
        &viewport,
    );
    dev.poll(wgpu::PollType::Wait { submission_index: Some(submission), timeout: None })?;

    // 读回像素
    let bytes_per_row = size.width * 4;
    let buffer = dev.create_buffer(&wgpu::BufferDescriptor {
        label: None,
        size: u64::from(bytes_per_row * size.height),
        usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
        mapped_at_creation: false,
    });
    let mut encoder = dev.create_command_encoder(&Default::default());
    encoder.copy_texture_to_buffer(
        wgpu::TexelCopyTextureInfo {
            texture: &target,
            mip_level: 0,
            origin: wgpu::Origin3d::ZERO,
            aspect: wgpu::TextureAspect::All,
        },
        wgpu::TexelCopyBufferInfo {
            buffer: &buffer,
            layout: wgpu::TexelCopyBufferLayout {
                offset: 0,
                bytes_per_row: Some(bytes_per_row),
                rows_per_image: Some(size.height),
            },
        },
        wgpu::Extent3d { width: size.width, height: size.height, depth_or_array_layers: 1 },
    );
    queue.submit([encoder.finish()]);
    buffer.slice(..).map_async(wgpu::MapMode::Read, |_| {});
    dev.poll(wgpu::PollType::Wait { submission_index: None, timeout: None })?;
    let data = buffer.slice(..).get_mapped_range();
    let mut out = File::create(path)?;
    out.write_all(format!("P6\n{} {}\n255\n", size.width, size.height).as_bytes())?;
    for px in data.chunks(4) {
        // BGRA -> RGB
        out.write_all(&[px[2], px[1], px[0]])?;
    }
    drop(data);
    println!("wrote {path} (rainbow={rainbow}, dark={dark})");
    Ok(())
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    tokio::runtime::Builder::new_current_thread().build()?.block_on(async {
        render(false, false, "/tmp/mode_light_off.ppm").await?;
        render(true, false, "/tmp/mode_light_on.ppm").await?;
        render(true, true, "/tmp/mode_dark_on.ppm").await?;
        Ok(())
    })
}
