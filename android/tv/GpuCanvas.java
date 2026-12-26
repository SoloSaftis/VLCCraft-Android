// SPDX-License-Identifier: GPL-2.0-or-later
package io.github.solosaftis.vlccraft;

import android.opengl.GLES20;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** One instance per GL context. Coordinates span 1920 x 1080 from the top left. */
final class GpuCanvas {
    private static final int STRIDE = 12;
    private static final int POSITION = 0, COLOR = 1;
    private static final boolean LITTLE = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
    private static final String VERTEX =
            "attribute vec2 position;\n" +
            "attribute vec4 color;\n" +
            "varying lowp vec4 ink;\n" +
            "void main(){ gl_Position=vec4(position*vec2(1.0/960.0,-1.0/540.0)" +
            "+vec2(-1.0,1.0),0.0,1.0); ink=color; }";
    private static final String FRAGMENT =
            "precision mediump float;\n" +
            "varying lowp vec4 ink;\n" +
            "void main(){ gl_FragColor=ink; }";
    private static final int STEPS = 128;
    private static final float[] COS = new float[STEPS+1], SIN = new float[STEPS+1];
    static {
        for (int i=0;i<STEPS;i++) {
            double angle = 2*Math.PI*i/STEPS;
            COS[i] = (float)Math.cos(angle);
            SIN[i] = (float)Math.sin(angle);
        }
        COS[STEPS] = 1;
    }

    private final ByteBuffer vertices = ByteBuffer.allocateDirect(12000 * 3 * STRIDE)
            .order(ByteOrder.nativeOrder());
    private final int program;

    GpuCanvas() {
        int vs = shader(GLES20.GL_VERTEX_SHADER, VERTEX);
        int fs = 0;
        try {
            fs = shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT);
            program = GLES20.glCreateProgram();
            GLES20.glAttachShader(program,vs);
            GLES20.glAttachShader(program,fs);
            GLES20.glBindAttribLocation(program,POSITION,"position");
            GLES20.glBindAttribLocation(program,COLOR,"color");
            GLES20.glLinkProgram(program);
            int[] result = new int[1];
            GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,result,0);
            if (result[0] == 0) {
                String log = GLES20.glGetProgramInfoLog(program);
                GLES20.glDeleteProgram(program);
                throw new IllegalStateException("Visualization program link failed. " + log);
            }
        } finally {
            GLES20.glDeleteShader(vs);
            if (fs != 0) GLES20.glDeleteShader(fs);
        }
    }

    private static int shader(int type, String source) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader,source);
        GLES20.glCompileShader(shader);
        int[] result = new int[1];
        GLES20.glGetShaderiv(shader,GLES20.GL_COMPILE_STATUS,result,0);
        if (result[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException("Visualization shader failed. " + log);
        }
        return shader;
    }

    void begin() {
        vertices.clear();
        GLES20.glUseProgram(program);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFuncSeparate(GLES20.GL_SRC_ALPHA,GLES20.GL_ONE_MINUS_SRC_ALPHA,
                GLES20.GL_ONE,GLES20.GL_ONE_MINUS_SRC_ALPHA);
        GLES20.glClearColor(0,0,0,1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER,0);
        GLES20.glEnableVertexAttribArray(POSITION);
        GLES20.glEnableVertexAttribArray(COLOR);
    }

    private void flush() {
        int count = vertices.position()/STRIDE;
        if (count == 0) return;
        vertices.flip();
        GLES20.glVertexAttribPointer(POSITION,2,GLES20.GL_FLOAT,false,STRIDE,vertices);
        vertices.position(8);
        GLES20.glVertexAttribPointer(COLOR,4,GLES20.GL_UNSIGNED_BYTE,true,STRIDE,vertices);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES,0,count);
        vertices.clear();
    }

    void end() {
        flush();
        GLES20.glDisableVertexAttribArray(COLOR);
        GLES20.glDisableVertexAttribArray(POSITION);
        GLES20.glDisable(GLES20.GL_BLEND);
    }

    private static int rgba(int argb) {
        int color = Integer.rotateLeft(argb,8);
        return LITTLE ? Integer.reverseBytes(color) : color;
    }

    private void vertex(float x, float y, int packed) {
        vertices.putFloat(x).putFloat(y).putInt(packed);
    }

    void tri(float x1, float y1, float x2, float y2, float x3, float y3, int argb) {
        if (vertices.remaining() < 3*STRIDE) flush();
        int c = rgba(argb);
        vertex(x1,y1,c);
        vertex(x2,y2,c);
        vertex(x3,y3,c);
    }

    private void quad(float x1,float y1,float x2,float y2,float x3,float y3,float x4,float y4,
                      int top,int bottom) {
        if (vertices.remaining() < 6*STRIDE) flush();
        int a = rgba(top), b = rgba(bottom);
        vertex(x1,y1,a);
        vertex(x2,y2,a);
        vertex(x3,y3,b);
        vertex(x1,y1,a);
        vertex(x3,y3,b);
        vertex(x4,y4,b);
    }

    void line(float x1,float y1,float x2,float y2,float thickness,int argb) {
        float dx = x2-x1, dy = y2-y1;
        float squared = dx*dx+dy*dy;
        if (!(squared > 0 && thickness > 0)) return;
        float factor = thickness*.5f/(float)Math.sqrt(squared);
        float x = -dy*factor, y = dx*factor;
        quad(x1+x,y1+y,x2+x,y2+y,x2-x,y2-y,x1-x,y1-y,argb,argb);
    }

    void rect(float left,float top,float right,float bottom,int argb) {
        quad(left,top,right,top,right,bottom,left,bottom,argb,argb);
    }

    void gradient(int topArgb,int bottomArgb) {
        quad(0,0,1920,0,1920,1080,0,1080,topArgb,bottomArgb);
    }

    void circle(float cx,float cy,float radius,int argb) {
        if (!(radius > 0)) return;
        int step = radius <= 8 ? 8 : radius <= 40 ? 4 : radius <= 160 ? 2 : 1;
        int c = rgba(argb);
        if (vertices.remaining() < (STEPS/step)*3*STRIDE) flush();
        float x = cx+radius, y = cy;
        for (int i=step;i<=STEPS;i+=step) {
            float nextX = cx+radius*COS[i], nextY = cy+radius*SIN[i];
            vertex(cx,cy,c);
            vertex(x,y,c);
            vertex(nextX,nextY,c);
            x = nextX;
            y = nextY;
        }
    }
}
