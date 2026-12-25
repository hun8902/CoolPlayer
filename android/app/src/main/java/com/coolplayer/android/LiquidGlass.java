package com.coolplayer.android;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import androidx.annotation.ChecksSdkIntAtLeast;
import androidx.annotation.RequiresApi;

/**
 * Glass surface floating over a GlassScene. Android 13+ bends the picture along the rim, Android 12 only
 * frosts it, and older versions fall back to the opaque dock surface.
 */
final class LiquidGlass extends Drawable {
  @ChecksSdkIntAtLeast(api = 31) static final boolean FROSTS = Build.VERSION.SDK_INT >= 31;
  @ChecksSdkIntAtLeast(api = 33) static final boolean BENDS = Build.VERSION.SDK_INT >= 33;

  private final View host;
  private final Drawable solid;
  private final float unit, radius;
  private final boolean dark;
  private final int margin;
  private final Path clip = new Path();
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private GlassScene scene;
  private RenderNode pane;
  private RenderEffect frost;
  private int paneWidth, paneHeight;
  private float glowX, glowY, glow, paneGlow = -1;

  LiquidGlass(MainActivity a, View host, int radius, GlassScene scene) {
    this.host = host;
    this.scene = scene;
    this.radius = a.dp(radius);
    unit = a.getResources().getDisplayMetrics().density;
    dark = a.darkTheme;
    margin = a.dp(24);
    solid = a.dockSurface(radius);
    if (FROSTS) scene.watch(host);
  }

  /** Gives a view a glass background with the soft, wide shadow of something floating. */
  static LiquidGlass floating(MainActivity a, View host, int radius, GlassScene scene) {
    LiquidGlass glass = new LiquidGlass(a, host, radius, scene);
    host.setBackground(glass);
    host.setElevation(a.dp(12));
    if (Build.VERSION.SDK_INT >= 28) {
      int shadow = a.darkTheme ? 0x80000000 : 0x40203050;
      host.setOutlineAmbientShadowColor(shadow);
      host.setOutlineSpotShadowColor(shadow);
    }
    return glass;
  }

  /** Light spreading through the glass from a touch, 0 to 1. */
  void glow(float x, float y, float amount) {
    glowX = x;
    glowY = y;
    glow = amount;
  }

  @ChecksSdkIntAtLeast(api = 33)
  boolean bends(Canvas canvas) { return BENDS && canvas.isHardwareAccelerated() && scene.isAttachedToWindow(); }

  @Override public void draw(Canvas canvas) {
    Rect b = getBounds();
    if (b.isEmpty()) return;
    if (!FROSTS || !canvas.isHardwareAccelerated() || !scene.isAttachedToWindow()) {
      solid.setBounds(b);
      solid.draw(canvas);
      return;
    }
    record(b.width(), b.height());
    if (BENDS) {
      canvas.drawRenderNode(pane);
      return;
    }
    clip.reset();
    clip.addRoundRect(0, 0, b.width(), b.height(), radius, radius, Path.Direction.CW);
    canvas.save();
    canvas.clipPath(clip);
    canvas.drawRenderNode(pane);
    canvas.drawColor(dark ? 0xb81c2028 : 0xc4ffffff);
    canvas.restore();
    paint.setStyle(Paint.Style.STROKE);
    paint.setStrokeWidth(unit);
    paint.setColor(dark ? 0x38ffffff : 0x1f33415c);
    canvas.drawRoundRect(unit / 2, unit / 2, b.width() - unit / 2, b.height() - unit / 2, radius, radius, paint);
  }

  @RequiresApi(31)
  private void record(int width, int height) {
    if (pane == null) {
      pane = new RenderNode("glass");
      frost = RenderEffect.createBlurEffect(9 * unit, 9 * unit, Shader.TileMode.CLAMP);
    }
    if (width != paneWidth || height != paneHeight || glow != paneGlow || glow > 0) {
      paneWidth = width;
      paneHeight = height;
      paneGlow = glow;
      pane.setPosition(-margin, -margin, width + margin, height + margin);
      pane.setRenderEffect(BENDS ? bend(width, height) : frost);
    }
    RecordingCanvas canvas = pane.beginRecording(width + 2 * margin, height + 2 * margin);
    canvas.translate(margin, margin);
    scene.paintBehind(canvas, host);
    pane.endRecording();
  }

  @RequiresApi(33)
  private RenderEffect bend(int width, int height) {
    Optics lens = Optics.shared(unit);
    lens.shape(margin, margin, margin + width, margin + height, radius);
    lens.curve(Math.min(radius, 16 * unit), 22 * unit, 1, 0);
    lens.colour(dark ? 0xff1b2029 : 0xffffffff, dark ? .54f : .48f, 1.7f);
    lens.light(dark ? .42f : .75f, dark ? 0 : .08f);
    lens.glow(margin + glowX, margin + glowY, glow * (dark ? .16f : .3f));
    return lens.effect(frost);
  }

  /** What the finished surface looks like, in the host's coordinates. */
  @RequiresApi(33)
  void paint(RecordingCanvas canvas) {
    scene.paintBehind(canvas, host);
    if (pane != null) canvas.drawRenderNode(pane);
  }

  @Override public void getOutline(Outline outline) { outline.setRoundRect(getBounds(), radius); }
  @Override public void setAlpha(int alpha) {}
  @Override public void setColorFilter(ColorFilter filter) {}
  @SuppressWarnings("deprecation")
  @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

  /** Rounded slab with a curved edge: refraction, magnification, tint and rim light in one pass. */
  @RequiresApi(33)
  static final class Optics {
    private static final String CODE =
        "uniform shader content;"
            + "uniform float4 box;"
            + "uniform float radius;"
            + "uniform float depth;"
            + "uniform float bend;"
            + "uniform float zoom;"
            + "uniform float fringe;"
            + "uniform float4 tint;"
            + "uniform float vivid;"
            + "uniform float rim;"
            + "uniform float shade;"
            + "uniform float3 glow;"
            + "uniform float unit;"
            + "half4 main(float2 at) {"
            + "  float2 middle = (box.xy + box.zw) * 0.5;"
            + "  float2 reach = (box.zw - box.xy) * 0.5;"
            + "  float2 p = at - middle;"
            + "  float2 q = abs(p) - reach + radius;"
            + "  float d = min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - radius;"
            + "  if (d > 1.0) return half4(0.0);"
            + "  float2 side = q.x > 0.0 && q.y > 0.0 ? normalize(q)"
            + "      : (q.x > q.y ? float2(1.0, 0.0) : float2(0.0, 1.0));"
            + "  float2 normal = side * float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);"
            + "  float t = clamp(1.0 + d / max(depth, 0.001), 0.0, 1.0);"
            + "  float2 push = normal * (1.0 - sqrt(max(0.0, 1.0 - t * t))) * bend;"
            + "  float2 source = middle + p / zoom;"
            + "  half4 c = content.eval(source - push);"
            + "  if (fringe > 0.0) {"
            + "    c.r = content.eval(source - push * (1.0 + fringe)).r;"
            + "    c.b = content.eval(source - push * (1.0 - fringe)).b;"
            + "  }"
            + "  float3 rgb = float3(c.rgb);"
            + "  rgb = mix(float3(dot(rgb, float3(0.2126, 0.7152, 0.0722))), rgb, vivid);"
            + "  rgb = mix(rgb, tint.rgb, tint.a);"
            + "  float facing = dot(normal, float2(-0.351, -0.936));"
            + "  float lit = facing > 0.0 ? facing * facing : facing * facing * 0.6;"
            + "  float line = smoothstep(-1.7 * unit, -0.4 * unit, d);"
            + "  rgb *= 1.0 - shade * t * t * (1.0 - 0.6 * lit);"
            + "  rgb += rim * line * (0.16 + 0.84 * lit);"
            + "  rgb += rim * 0.14 * t * t * lit;"
            + "  float away = distance(at, glow.xy) / (64.0 * unit);"
            + "  rgb += glow.z * exp(-away * away);"
            + "  return half4(half3(clamp(rgb, 0.0, 1.0)), 1.0) * half(clamp(0.5 - d, 0.0, 1.0));"
            + "}";
    private static Optics shared;
    private final RuntimeShader shader = new RuntimeShader(CODE);

    /** Compiled once; every surface sets its own uniforms before asking for an effect, always on the UI thread. */
    static Optics shared(float unit) {
      if (shared == null) shared = new Optics();
      shared.shader.setFloatUniform("unit", unit);
      return shared;
    }

    void shape(float left, float top, float right, float bottom, float radius) {
      shader.setFloatUniform("box", left, top, right, bottom);
      shader.setFloatUniform("radius", Math.min(radius, Math.min(right - left, bottom - top) / 2));
    }

    /** A positive bend pulls the rim's picture from inside the glass, a negative one from outside. */
    void curve(float depth, float bend, float zoom, float fringe) {
      shader.setFloatUniform("depth", depth);
      shader.setFloatUniform("bend", bend);
      shader.setFloatUniform("zoom", zoom);
      shader.setFloatUniform("fringe", fringe);
    }

    void colour(int tint, float amount, float vivid) {
      shader.setFloatUniform("tint", Color.red(tint) / 255f, Color.green(tint) / 255f,
          Color.blue(tint) / 255f, amount);
      shader.setFloatUniform("vivid", vivid);
    }

    void light(float rim, float shade) {
      shader.setFloatUniform("rim", rim);
      shader.setFloatUniform("shade", shade);
    }

    void glow(float x, float y, float amount) { shader.setFloatUniform("glow", x, y, amount); }

    /** Uniforms are copied when the effect is made, so ask for a new one after every change. */
    RenderEffect effect(RenderEffect first) {
      RenderEffect glass = RenderEffect.createRuntimeShaderEffect(shader, "content");
      return first == null ? glass : RenderEffect.createChainEffect(glass, first);
    }
  }
}
