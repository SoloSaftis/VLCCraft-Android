// SPDX-License-Identifier: GPL-3.0-only
//! Stateless, in-memory TrueHD object playback for independent major-sync chunks.
use oadec_engine::object_stream::{
    ObjectCodec, ObjectEnd, ObjectEvent, ObjectSink, SinkResult, decode_object_reader,
};
use oadec_render::{Layout, RenderOptions, Renderer, SmallLayout, Trims, layout, program_elements};
use oadec_spatial::program::{Program, Timeline, declared_warp};

const MAX_BYTES: usize = 8 * 1024 * 1024;
const MAX_FRAMES: usize = 48_000 * 4;

struct Chunk {
    layout: &'static Layout,
    columns: usize,
    timeline: Timeline,
    renderer: Option<Renderer>,
    // Stage PCM until the complete metadata timeline is known. An independent
    // chunk can start a few access units before its first metadata payload.
    input: Vec<f32>,
    limit: usize,
}

impl ObjectSink for Chunk {
    fn on_event(&mut self, event: ObjectEvent<'_>) -> SinkResult {
        match event {
            ObjectEvent::Opened(c) => {
                if c.codec != ObjectCodec::TrueHd
                    || c.sample_rate != 48_000
                    || !(1..=16).contains(&c.columns.len())
                    || self.columns != 0
                {
                    return Err(std::io::Error::other("unsupported programme").into());
                }
                self.columns = c.columns.len();
                self.timeline.set_truehd_rate(c.sample_rate);
            }
            ObjectEvent::Metadata(m) => {
                if !m.size_ok || m.matched_columns != self.columns {
                    return Err(std::io::Error::other("inconsistent metadata").into());
                }
                let o = m.payload;
                if self.renderer.is_none() {
                    let program = Program::from_oamd(o);
                    if program.elements() != self.columns || program.isf_objects != 0 {
                        return Err(std::io::Error::other("unsupported object layout").into());
                    }
                    let options = RenderOptions {
                        small: SmallLayout::for_warp_mode(declared_warp(o)),
                        ..Default::default()
                    };
                    self.renderer = Some(Renderer::with_options(
                        self.layout,
                        &program_elements(&program),
                        options,
                    )?);
                }
                let r = self.renderer.as_mut().unwrap();
                let mut queued = Ok(());
                self.timeline
                    .push(o, m.base_sample, m.container_offset.into(), |event| {
                        if queued.is_ok() {
                            queued = r.push_event(event);
                        }
                    })?;
                queued?;
                r.set_bed_distribution(
                    o.program.bed_chan_distribute,
                    &o.program.beds,
                    m.first_sample,
                );
                if let Some(trim) = o.trim_element() {
                    let trims = Trims::from_element(trim);
                    if &trims != r.trims() {
                        r.set_trims(trims, m.first_sample);
                    }
                }
            }
            ObjectEvent::Pcm(b) => {
                if self.columns == 0
                    || b.columns != self.columns
                    || b.first_sample != (self.input.len() / self.columns) as u64
                    || b.frames > self.limit - self.input.len() / self.columns
                    || b.pcm.len() != b.frames * self.columns
                {
                    return Err(std::io::Error::other("invalid PCM extent").into());
                }
                self.input
                    .extend(b.pcm.iter().map(|&v| v as f32 / 8_388_608.0));
            }
            _ => {}
        }
        Ok(())
    }
}

fn render(bytes: &[u8], capacity: usize, channels: usize) -> Option<Vec<f32>> {
    let target = layout(match channels {
        2 => "2.0",
        6 => "5.1",
        8 => "7.1",
        _ => return None,
    })?;
    if bytes.get(4..8)? != [0xf8, 0x72, 0x6f, 0xba] {
        return None;
    }
    let mut sink = Chunk {
        layout: target,
        columns: 0,
        timeline: Timeline::default(),
        renderer: None,
        input: Vec::new(),
        limit: (capacity / channels).min(MAX_FRAMES),
    };
    let ObjectEnd::Complete(stats) =
        decode_object_reader(bytes, &Default::default(), &mut sink).ok()?
    else {
        return None;
    };
    let frames = usize::try_from(stats.samples).ok()?;
    if frames == 0
        || frames > sink.limit
        || stats.payloads == 0
        || stats.errors != 0
        || frames * sink.columns != sink.input.len()
    {
        return None;
    }
    let mut output = vec![0.0; frames * channels];
    sink.renderer?.render(&sink.input, &mut output);
    for v in &mut output {
        if !v.is_finite() {
            return None;
        }
        *v = v.clamp(-1.0, 1.0);
    }
    Some(output)
}

/// Return frames of interleaved 48 kHz f32, or zero without touching output.
/// Layouts: L R, L R C LFE Ls Rs, or L R C LFE Lb Rb Ls Rs.
/// Each call accepts up to four seconds and 8 MiB. No state survives a seek.
///
/// # Safety
/// The caller provides readable input of len bytes and exclusive, aligned
/// storage for capacity_samples floats. Both ranges must remain valid for
/// the duration of this call and must not overlap.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn oa_render(
    data: *const u8,
    len: usize,
    out: *mut f32,
    capacity_samples: usize,
    channels: u32,
) -> usize {
    if data.is_null()
        || out.is_null()
        || !out.is_aligned()
        || !(8..=MAX_BYTES).contains(&len)
        || !matches!(channels, 2 | 6 | 8)
        || capacity_samples < channels as usize
        || capacity_samples > isize::MAX as usize / size_of::<f32>()
    {
        return 0;
    }
    let result = std::panic::catch_unwind(|| {
        let bytes = unsafe { std::slice::from_raw_parts(data, len) };
        render(bytes, capacity_samples, channels as usize)
    });
    #[cfg(target_os = "android")]
    {
        use std::sync::atomic::{AtomicUsize, Ordering};
        static COUNT: AtomicUsize = AtomicUsize::new(0);
        #[link(name = "log")]
        unsafe extern "C" {
            fn __android_log_write(prio: i32, tag: *const std::ffi::c_char, msg: *const std::ffi::c_char) -> i32;
        }
        let success = matches!(&result, Ok(Some(_)));
        if !success || COUNT.fetch_add(1, Ordering::Relaxed) % 100 == 0 {
            let message = if success { c"Rendered TrueHD objects to PCM" } else { c"Object render rejected" };
            unsafe { __android_log_write(4, c"CraftObjects".as_ptr(), message.as_ptr()); }
        }
    }
    let Ok(Some(pcm)) = result else {
        return 0;
    };
    unsafe {
        std::ptr::copy_nonoverlapping(pcm.as_ptr(), out, pcm.len());
    }
    pcm.len() / channels as usize
}
