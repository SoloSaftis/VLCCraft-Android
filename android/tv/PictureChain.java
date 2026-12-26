// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.opengl.GLES11Ext;
import android.opengl.GLES31;
import android.opengl.Matrix;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Map;

import static android.opengl.GLES31.*;

/** The GPU passes behind the picture engine. Every call needs the owning ES 3.1 context current. */
final class PictureChain {
    static final class GpuException extends RuntimeException { GpuException(String m) { super(m); } }

    private static final class Program {
        final int id;
        private final Map<String, Integer> places = new HashMap<>();
        Program(int id) { this.id = id; }
        int at(String name) {
            Integer p = places.get(name);
            if (p == null) places.put(name, p = glGetUniformLocation(id, name));
            return p;
        }
    }
    private static final class Target {
        int texture, frame, w, h, format;
        void free() {
            if (texture != 0) glDeleteTextures(1, new int[]{texture}, 0);
            if (frame != 0) glDeleteFramebuffers(1, new int[]{frame}, 0);
            texture = frame = w = h = 0;
        }
        boolean fit(int width, int height, int fmt) {
            if (texture != 0 && w == width && h == height && format == fmt) return false;
            free();
            int[] id = new int[1];
            glGenTextures(1, id, 0); texture = id[0];
            glBindTexture(GL_TEXTURE_2D, texture);
            glTexStorage2D(GL_TEXTURE_2D, 1, fmt, width, height);
            filter(GL_TEXTURE_2D, fmt == GL_RGBA16F ? GL_NEAREST : GL_LINEAR);
            if (fmt != GL_RGBA16F) {
                glGenFramebuffers(1, id, 0); frame = id[0];
                glBindFramebuffer(GL_FRAMEBUFFER, frame);
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
                if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
                    throw new GpuException("Picture buffer rejected");
            }
            w = width; h = height; format = fmt;
            return true;
        }
    }

    private final Map<String, Program> programs = new HashMap<>();
    private final Target first = new Target(), doubled = new Target(), wide = new Target();
    private final Target[] detail = {new Target(), new Target()}, features = {new Target(), new Target()};
    private final int[] coefficients = new int[14];
    private int lut, turn, vertexArray;
    private boolean lutActive, pastValid;
    private final float[] mat = new float[16], tmp = new float[16], flip = new float[16];
    final int maxTexture;
    final boolean compute;
    /** ES 3.1, which the edge-aware scalers need. Everything else also runs on ES 3.0. */
    final boolean modern;
    private final int maxUniformBlock;
    private final ByteBuffer[] weights = new ByteBuffer[2];

    /** 360° view direction in radians. */
    float yaw, pitch;

    PictureChain() {
        int[] v = new int[1];
        glGetIntegerv(GL_MAX_TEXTURE_SIZE, v, 0); maxTexture = v[0];
        glGetIntegerv(GL_MAX_UNIFORM_BLOCK_SIZE, v, 0); maxUniformBlock = v[0];
        glGetIntegerv(GL_MAJOR_VERSION, v, 0);
        int major = v[0];
        glGetIntegerv(GL_MINOR_VERSION, v, 0);
        modern = major > 3 || major == 3 && v[0] >= 1;
        v[0] = 0;
        if (modern) glGetIntegerv(GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS, v, 0);
        compute = v[0] >= 64;
        glGetError();
        glGenVertexArrays(1, v, 0); vertexArray = v[0];
        Matrix.setIdentityM(flip, 0);
        flip[5] = -1; flip[13] = 1;
    }

    /** Raw little-endian floats of all seven passes, or null when the network is unavailable. */
    void weights(boolean quality, ByteBuffer data) {
        int need = 0;
        for (int n = 0; n < 7; n++) need += PictureShaders.vectors(quality, n) * 16;
        weights[quality ? 1 : 0] = data != null && data.remaining() == need ? data : null;
    }
    boolean available(int engine) {
        return engine == UpscalePolicy.STANDARD || engine < UpscalePolicy.BALANCED && modern || compute && weights[engine == UpscalePolicy.QUALITY ? 1 : 0] != null;
    }

    private static void filter(int target, int mode) {
        glTexParameteri(target, GL_TEXTURE_MIN_FILTER, mode);
        glTexParameteri(target, GL_TEXTURE_MAG_FILTER, mode);
        glTexParameteri(target, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(target, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        if (target == GL_TEXTURE_3D) glTexParameteri(target, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
    }

    private int shader(int type, String text) {
        int s = glCreateShader(type);
        glShaderSource(s, modern ? text : text.replace("#version 310 es", "#version 300 es"));
        glCompileShader(s);
        int[] ok = new int[1];
        glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0);
        if (ok[0] != 0) return s;
        String log = glGetShaderInfoLog(s);
        glDeleteShader(s);
        throw new GpuException("Shader rejected: " + log);
    }

    private Program program(String key, String fragment, String computeText) {
        Program p = programs.get(key);
        if (p != null) return p;
        int id = glCreateProgram(), a = 0, b = 0;
        try {
            a = computeText != null ? shader(GL_COMPUTE_SHADER, computeText) : shader(GL_VERTEX_SHADER, PictureShaders.VERTEX);
            glAttachShader(id, a);
            if (computeText == null) glAttachShader(id, b = shader(GL_FRAGMENT_SHADER, fragment));
            glLinkProgram(id);
            int[] ok = new int[1];
            glGetProgramiv(id, GL_LINK_STATUS, ok, 0);
            if (ok[0] == 0) throw new GpuException("Program rejected: " + glGetProgramInfoLog(id));
            programs.put(key, p = new Program(id));
            return p;
        } finally {
            if (a != 0) glDeleteShader(a);
            if (b != 0) glDeleteShader(b);
            if (p == null) glDeleteProgram(id);
        }
    }

    private Program network(boolean quality, int n) {
        boolean storage = PictureShaders.vectors(quality, n) * 16 > maxUniformBlock;
        return program("net" + quality + n, null, PictureShaders.liveAction(quality, n, storage));
    }

    /** Compile and allocate everything an engine needs, so a later switch shows no hitch. */
    void prepare(int engine) {
        switch (engine) {
            case UpscalePolicy.GSR: program("gsrfalse", PictureShaders.gsr(false), null); break;
            case UpscalePolicy.FSR:
                program("easu", PictureShaders.easu(), null);
                program("rcasfalse", PictureShaders.rcas(false), null);
                break;
            case UpscalePolicy.BALANCED: case UpscalePolicy.QUALITY: {
                boolean quality = engine == UpscalePolicy.QUALITY;
                if (!available(engine)) throw new GpuException("LiveActionSR needs compute shaders");
                ByteBuffer all = weights[quality ? 1 : 0].duplicate();
                for (int n = 0; n < 7; n++) {
                    network(quality, n);
                    int slot = (quality ? 7 : 0) + n, bytes = PictureShaders.vectors(quality, n) * 16;
                    if (coefficients[slot] == 0) {
                        int[] id = new int[1];
                        glGenBuffers(1, id, 0);
                        glBindBuffer(GL_UNIFORM_BUFFER, id[0]);
                        glBufferData(GL_UNIFORM_BUFFER, bytes, all, GL_STATIC_DRAW);
                        coefficients[slot] = id[0];
                    }
                    all.position(all.position() + bytes);
                }
                break;
            }
        }
    }

    void lut(PictureLut table) {
        lutActive = table != null && !table.neutral();
        if (!lutActive) return;
        if (lut == 0) {
            int[] id = new int[1];
            glGenTextures(1, id, 0); lut = id[0];
            glBindTexture(GL_TEXTURE_3D, lut);
            glTexStorage3D(GL_TEXTURE_3D, 1, GL_RGB10_A2, PictureLut.SIZE, PictureLut.SIZE, PictureLut.SIZE);
            filter(GL_TEXTURE_3D, GL_LINEAR);
        }
        glBindTexture(GL_TEXTURE_3D, lut);
        glTexSubImage3D(GL_TEXTURE_3D, 0, 0, 0, 0, PictureLut.SIZE, PictureLut.SIZE, PictureLut.SIZE,
            GL_RGBA, GL_UNSIGNED_INT_2_10_10_10_REV, IntBuffer.wrap(table.build()));
    }

    private void bind(int unit, int target, int texture) {
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(target, texture);
    }

    private void draw(Program p, int frame, int x, int y, int w, int h, float[] view) {
        glBindFramebuffer(GL_FRAMEBUFFER, frame);
        // Tile GPUs would otherwise reload the previous picture from memory.
        if (frame != 0) glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, new int[]{GL_COLOR_ATTACHMENT0}, 0);
        glViewport(x, y, w, h);
        glUniformMatrix4fv(p.at("view"), 1, false, view, 0);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    }

    static final class Frame {
        int texture, w, h;          // Decoder picture and its visible size.
        boolean external;           // SurfaceTexture rather than a plain 2D texture.
        float[] transform;          // SurfaceTexture matrix.
        int engine;
        int x, y, outW, outH;       // Fitted rectangle in output pixels, from the bottom left.
        int fullW, fullH;
        boolean hdrOutput;
        float seconds;
        int target;                 // Framebuffer, 0 for the window.
    }

    private static final double[] LUMA_709 = {.2126, .7152, .0722}, LUMA_601 = {.299, .587, .114};

    /** Rotation 0..3 quarter turns when exact, or -1 for a free angle. */
    static int quarter(int degrees) { return degrees % 90 == 0 ? Math.floorMod(degrees / 90, 4) : -1; }

    private Program output(int engine, boolean grain, int present, boolean free) {
        String key = engine == UpscalePolicy.GSR ? "gsr" + grain : engine == UpscalePolicy.FSR ? "easu"
            : "show" + present + (free ? "free" : "");
        String text = engine == UpscalePolicy.GSR ? PictureShaders.gsr(grain) : engine == UpscalePolicy.FSR ? PictureShaders.easu()
            : PictureShaders.present(present);
        return program(key, text, null);
    }

    /** Use the same shader variants as a real SurfaceTexture frame, before attaching VLC. */
    void prepareVideo(int engine, PictureConfig c) {
        Frame f = new Frame();
        f.engine = engine;
        f.external = true;
        passes(f, c, true);
    }

    /** Draws one picture. Returns a short name of the passes that ran. */
    String draw(Frame f, PictureConfig c) { return passes(f, c, false); }

    private String passes(Frame f, PictureConfig c, boolean prepareOnly) {
        glBindVertexArray(vertexArray);
        glDisable(GL_BLEND);
        float seed = f.seconds - (float)Math.floor(f.seconds / 64) * 64;

        int ingest = (f.external ? PictureShaders.OES : 0) | (lutActive ? PictureShaders.LUT : 0)
            | (c.pick("posterize") > 1 ? PictureShaders.POSTER : 0)
            | (c.pick("select") == 1 ? PictureShaders.THRESHOLD : c.pick("select") == 2 ? PictureShaders.EXTRACT : 0);
        float trail = c.get("trail"), steady = c.get("steady");
        int field = c.pick("deinterlace"), outline = c.pick("outline");
        int spatial = (c.get("sharpen") > 0 ? PictureShaders.SHARPEN : 0) | (c.get("deband") > 0 ? PictureShaders.DEBAND : 0)
            | (c.get("denoise") > 0 ? PictureShaders.DENOISE : 0) | (c.get("blur") > 0 ? PictureShaders.BLUR : 0)
            | (field == 1 ? PictureShaders.FIELD_LINEAR : field == 2 ? PictureShaders.FIELD_BLEND : field == 3 ? PictureShaders.FIELD_ADAPT : 0)
            | (outline == 3 ? PictureShaders.CARTOON : outline > 0 ? PictureShaders.GRADIENT : 0)
            | (c.pick("motion") == 1 ? PictureShaders.MOTION : trail > 0 || steady > 0 || c.get("denoise") > 0 ? PictureShaders.HISTORY : 0);
        int projection = c.pick("projection"), stereo = c.pick("stereo");
        int present = (projection > 0 ? PictureShaders.SPHERE : 0) | (c.pick("wave") == 1 ? PictureShaders.WAVE : 0)
            | (c.pick("ripple") == 1 ? PictureShaders.RIPPLE : 0) | (c.pick("mirror") == 1 ? PictureShaders.MIRROR : 0)
            | (stereo == 3 ? PictureShaders.ANAGLYPH : 0) | (c.pick("psychedelic") == 1 ? PictureShaders.PSYCHEDELIC : 0)
            | (c.get("grain") > 0 ? PictureShaders.GRAIN : 0);
        int turns = quarter(c.pick("rotate"));
        boolean free = turns < 0;
        // Effects that bend the picture sample it freely, so they replace the edge-aware scalers.
        int bent = present & ~PictureShaders.GRAIN;
        int engine = bent != 0 || free ? UpscalePolicy.STANDARD : f.engine;

        boolean single = spatial == 0 && present == 0 && !free && engine == UpscalePolicy.STANDARD;
        Program p = program("in" + ingest, PictureShaders.ingest(ingest), null);
        if (prepareOnly) {
            if (!single) {
                if (spatial != 0) program("detail" + spatial, PictureShaders.spatial(spatial), null);
                if (engine >= UpscalePolicy.BALANCED) prepare(engine);
                boolean grain = c.get("grain") > 0;
                output(engine, grain, present, free);
                if (engine == UpscalePolicy.FSR) program("rcas" + grain, PictureShaders.rcas(grain), null);
            }
            return null;
        }

        // Output corner (0,0) is bottom left. Buffers inside the chain keep the top row first.
        float left = c.get("cropLeft"), right = c.get("cropRight"), top = c.get("cropTop"), bottom = c.get("cropBottom");
        float sx = 1 - left - right, sy = 1 - top - bottom, ox = left, oy = top;
        if (stereo == 1) { sx *= .5f; ox *= .5f; }
        else if (stereo == 2) { sy *= .5f; oy *= .5f; }
        float[] place = new float[16];
        Matrix.setIdentityM(place, 0);
        Matrix.translateM(place, 0, ox, oy, 0);
        Matrix.scaleM(place, 0, sx, sy, 1);
        Matrix.translateM(place, 0, .5f, .5f, 0);
        int mirrored = c.pick("flip");
        Matrix.scaleM(place, 0, mirrored == 1 ? -1 : 1, mirrored == 2 ? -1 : 1, 1);
        float aspect = f.outW / (float)Math.max(1, f.outH);
        if (free) Matrix.scaleM(place, 0, 1 / aspect, 1, 1);
        Matrix.rotateM(place, 0, -c.pick("rotate"), 0, 0, 1);
        if (free) {
            Matrix.scaleM(place, 0, aspect, 1, 1);
            double a = Math.toRadians(c.pick("rotate"));
            // Shrink until every corner is visible.
            float s = (float)Math.max(Math.abs(Math.cos(a)) + Math.abs(Math.sin(a)) / aspect,
                Math.abs(Math.cos(a)) + Math.abs(Math.sin(a)) * aspect);
            Matrix.scaleM(place, 0, s, s, 1);
        }
        Matrix.translateM(place, 0, -.5f, -.5f, 0);
        Matrix.multiplyMM(tmp, 0, place, 0, flip, 0);
        System.arraycopy(tmp, 0, place, 0, 16);

        float[] decoder = new float[16];
        if (f.transform != null) Matrix.multiplyMM(decoder, 0, f.transform, 0, flip, 0);
        else Matrix.setIdentityM(decoder, 0);

        glBindFramebuffer(GL_FRAMEBUFFER, f.target);
        glViewport(0, 0, f.fullW, f.fullH);
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);

        glUseProgram(p.id);
        glUniform1i(p.at("src"), 0);
        glUniform1i(p.at("lut"), 1);
        glUniform4f(p.at("fx"), Math.max(1, c.pick("posterize") - 1), 0, 0, 0);
        int rgb = PictureConfig.KEYS[c.pick("key")];
        glUniform4f(p.at("key"), (rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f, c.get("similar"));
        float x0 = decoder[12], y0 = decoder[13], x1 = decoder[0] + decoder[4] + x0, y1 = decoder[1] + decoder[5] + y0;
        glUniform4f(p.at("inside"), Math.min(x0, x1), Math.min(y0, y1), Math.max(x0, x1), Math.max(y0, y1));
        bind(1, GL_TEXTURE_3D, lutActive ? lut : 0);
        bind(0, f.external ? GLES11Ext.GL_TEXTURE_EXTERNAL_OES : GL_TEXTURE_2D, f.texture);
        if (single) {
            Matrix.multiplyMM(mat, 0, decoder, 0, place, 0);
            // The clamp above may not cut away a mirrored or cropped view, which stays inside it.
            glBindFramebuffer(GL_FRAMEBUFFER, f.target);
            glViewport(f.x, f.y, f.outW, f.outH);
            glUniformMatrix4fv(p.at("view"), 1, false, mat, 0);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
            pastValid = false;
            return UpscalePolicy.NAMES[0];
        }
        int format = f.hdrOutput ? GL_RGB10_A2 : GL_RGBA8;
        first.fit(f.w, f.h, format);
        draw(p, first.frame, 0, 0, f.w, f.h, decoder);
        Target now = first;

        if (spatial != 0) {
            for (Target t : detail) if (t.fit(f.w, f.h, format)) pastValid = false;
            Target out = detail[turn], past = detail[turn ^ 1];
            turn ^= 1;
            p = program("detail" + spatial, PictureShaders.spatial(spatial), null);
            glUseProgram(p.id);
            glUniform1i(p.at("src"), 0);
            glUniform1i(p.at("past"), 1);
            glUniform2f(p.at("px"), 1f / f.w, 1f / f.h);
            glUniform4f(p.at("fx"), c.get("sharpen"), Math.max(1, c.get("deband")), .02f + .12f * c.get("denoise"), Math.max(.25f, c.get("blur")));
            glUniform4f(p.at("mixing"), pastValid ? trail : 0,
                pastValid ? Math.max(steady * .85f, c.get("denoise") * .6f) : 0, 0, outline == 2 ? 1 : 0);
            glUniform1f(p.at("seed"), seed);
            bind(1, GL_TEXTURE_2D, pastValid ? past.texture : now.texture);
            bind(0, GL_TEXTURE_2D, now.texture);
            draw(p, out.frame, 0, 0, f.w, f.h, IDENTITY);
            now = out;
            pastValid = true;
        } else pastValid = false;

        if (engine >= UpscalePolicy.BALANCED) now = network(f, now, engine == UpscalePolicy.QUALITY);

        boolean grain = c.get("grain") > 0;
        p = output(engine, grain, present, free);
        glUseProgram(p.id);
        glUniform1i(p.at("src"), 0);
        float px = 1f / now.w, py = 1f / now.h;
        glUniform2f(p.at("px"), px, py);
        float bx = ox, by = oy, ex = ox + sx, ey = oy + sy;
        if (projection == 2) ey = by + sy * .5f;
        if (projection == 3) ex = bx + sx * .5f;
        glUniform2f(p.at("seen"), projection == 3 ? .5f : 1, projection == 2 ? .5f : 1);
        glUniform4f(p.at("bounds"), bx + px * .5f, by + py * .5f, ex - px * .5f, ey - py * .5f);
        glUniform4f(p.at("look"), yaw, pitch, (float)Math.tan(Math.toRadians(c.get("field")) / 2), aspect);
        glUniform4f(p.at("fx"), c.get("grain") * .02f, .8f, 0, 0);
        glUniform1f(p.at("seed"), seed);
        if (engine == UpscalePolicy.FSR) wide.fit(f.outW, f.outH, format);
        bind(0, GL_TEXTURE_2D, now.texture);
        if (engine == UpscalePolicy.FSR) {
            // Keep the top row first until the final pass.
            Matrix.multiplyMM(mat, 0, place, 0, flip, 0);
            draw(p, wide.frame, 0, 0, f.outW, f.outH, mat);
            p = program("rcas" + grain, PictureShaders.rcas(grain), null);
            glUseProgram(p.id);
            glUniform1i(p.at("src"), 0);
            glUniform2f(p.at("px"), 1f / f.outW, 1f / f.outH);
            glUniform4f(p.at("fx"), c.get("grain") * .02f, .8f, 0, 0);
            glUniform1f(p.at("seed"), seed);
            bind(0, GL_TEXTURE_2D, wide.texture);
            place = flip;
        }
        if (free) {
            // The picture's own edge, not its smeared border, must end the rotated frame.
            int margin = (int)Math.ceil(Math.max(f.outW, f.outH) * .001);
            glEnable(GL_SCISSOR_TEST);
            glScissor(f.x + margin, f.y + margin, f.outW - 2 * margin, f.outH - 2 * margin);
        }
        glBindFramebuffer(GL_FRAMEBUFFER, f.target);
        glViewport(f.x, f.y, f.outW, f.outH);
        glUniformMatrix4fv(p.at("view"), 1, false, place, 0);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        if (free) glDisable(GL_SCISSOR_TEST);
        return UpscalePolicy.NAMES[engine];
    }

    private static final float[] IDENTITY = {1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1};

    private Target network(Frame f, Target source, boolean quality) {
        prepare(quality ? UpscalePolicy.QUALITY : UpscalePolicy.BALANCED);
        int groups = PictureShaders.groups(quality);
        for (Target t : features) t.fit(f.w * groups, f.h, GL_RGBA16F);
        doubled.fit(f.w * 2, f.h * 2, GL_RGBA8);
        double[] weigh = f.w > 1024 || f.h > 576 ? LUMA_709 : LUMA_601;
        for (int n = 0; n < 7; n++) {
            Program p = network(quality, n);
            glUseProgram(p.id);
            glUniform1i(p.at("src"), 0);
            glUniform1i(p.at("rgb"), 1);
            glUniform2i(p.at("sz"), f.w, f.h);
            glUniform3f(p.at("weigh"), (float)weigh[0], (float)weigh[1], (float)weigh[2]);
            boolean storage = PictureShaders.vectors(quality, n) * 16 > maxUniformBlock;
            glBindBufferBase(storage ? GL_SHADER_STORAGE_BUFFER : GL_UNIFORM_BUFFER, 0, coefficients[(quality ? 7 : 0) + n]);
            bind(1, GL_TEXTURE_2D, source.texture);
            bind(0, GL_TEXTURE_2D, n == 0 ? source.texture : features[n - 1 & 1].texture);
            glBindImageTexture(0, n == 6 ? doubled.texture : features[n & 1].texture, 0, false, 0, GL_WRITE_ONLY,
                n == 6 ? GL_RGBA8 : GL_RGBA16F);
            glDispatchCompute((f.w * (n == 6 ? 1 : groups) + 7) / 8, (f.h + 7) / 8, 1);
            glMemoryBarrier(GL_TEXTURE_FETCH_BARRIER_BIT | GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
        }
        return doubled;
    }

    /** Free large buffers after stepping down to a lighter engine. */
    void trim(int engine) {
        if (engine < UpscalePolicy.BALANCED) {
            for (Target t : features) t.free();
            doubled.free();
        }
        if (engine != UpscalePolicy.FSR) wide.free();
    }

    void forget() { pastValid = false; }

    /**
     * Cost of every engine in milliseconds per megapixel on this GPU, by timing a small tile.
     * Runs once per GPU and is cached by the caller. Networks count source megapixels.
     */
    double[] measure(int limit) {
        double[] result = new double[5];
        // Small tiles overstate the cost of light passes, so those fill a 1080p buffer. The
        // networks get a small tile instead: a slow GPU needs seconds for a full picture.
        final int w = 160, h = 90, outW = 1920, outH = 1080;
        ByteBuffer noise = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < w * h; i++) {
            int v = (i % w / 9 + i / w / 7) % 2 * 120 + (i * 7919 >> 5 & 63) + 30;
            noise.putInt(0xff000000 | v << 16 | v << 8 | v);
        }
        noise.flip();
        Target source = new Target(), out = new Target();
        PictureConfig plain = new PictureConfig();
        boolean table = lutActive;
        lutActive = false;
        try {
            source.fit(w, h, GL_RGBA8);
            out.fit(outW, outH, GL_RGBA8);
            glBindTexture(GL_TEXTURE_2D, source.texture);
            glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, noise);
            Frame f = new Frame();
            f.texture = source.texture; f.w = w; f.h = h; f.outW = f.fullW = outW; f.outH = f.fullH = outH;
            f.target = out.frame;
            for (int e = 0; e <= limit; e++) {
                if (!available(e)) continue;
                try {
                    f.engine = e;
                    prepare(e);
                    long first = System.nanoTime();
                    draw(f, plain);
                    drain(out.frame);
                    // A lone draw runs at the GPU's idle clock and overstates the cost several
                    // times. Keep it busy long enough to reach the clock that playback gets.
                    int count = (int)Math.max(1, Math.min(16, 400e6 / (System.nanoTime() - first)));
                    double best = Double.MAX_VALUE;
                    for (int trial = 0; trial < (count == 1 ? 1 : 4); trial++) {
                        long t = System.nanoTime();
                        for (int i = 0; i < count; i++) { draw(f, plain); glFlush(); }
                        drain(out.frame);
                        best = Math.min(best, (System.nanoTime() - t) / 1e6 / count);
                    }
                    if (e >= UpscalePolicy.BALANCED)
                        result[e] = Math.max(.01, best - result[0] * outW * outH / 1e6) / (w * h / 1e6);
                    else result[e] = best / (outW * outH / 1e6);
                    // A network this slow cannot reach any film. Skip the wider one.
                    if (e == UpscalePolicy.BALANCED && result[e] > 400) break;
                } catch (GpuException rejected) {
                    android.util.Log.w("CraftPicture", UpscalePolicy.NAMES[e] + " unavailable: " + rejected.getMessage());
                }
            }
        } finally {
            source.free();
            out.free();
            trim(0);
            lutActive = table;
            while (glGetError() != 0) { /* Leave no stale error for the first real frame. */ }
        }
        return result;
    }

    /** glFinish returns early on some tile GPUs. Reading a pixel does not. */
    static void drain(int frame) {
        ByteBuffer one = ByteBuffer.allocateDirect(4);
        glBindFramebuffer(GL_FRAMEBUFFER, frame);
        glReadPixels(0, 0, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, one);
    }

    void release() {
        for (Program p : programs.values()) glDeleteProgram(p.id);
        programs.clear();
        for (Target t : new Target[]{first, doubled, wide, detail[0], detail[1], features[0], features[1]}) t.free();
        for (int i = 0; i < coefficients.length; i++)
            if (coefficients[i] != 0) { glDeleteBuffers(1, coefficients, i); coefficients[i] = 0; }
        if (lut != 0) glDeleteTextures(1, new int[]{lut}, 0);
        glDeleteVertexArrays(1, new int[]{vertexArray}, 0);
        lut = 0;
    }
}
