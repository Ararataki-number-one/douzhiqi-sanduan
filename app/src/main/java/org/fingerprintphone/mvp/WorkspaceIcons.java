package org.fingerprintphone.mvp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/** Crisp 24-unit Apple-proportioned vector icons matching yuanying-chat optical stroke discipline. */
final class WorkspaceIcons {
    private WorkspaceIcons() {}

    static Icon drawable(String name, int color) {
        return new Icon(name, color, false);
    }

    static Icon drawable(String name, int color, boolean solid) {
        return new Icon(name, color, solid);
    }

    static Drawable sized(Context context, String name, int color, float sizeDp) {
        Icon icon = new Icon(name, color, false);
        int px = UiTheme.dp(context, sizeDp);
        icon.setBounds(0, 0, px, px);
        return icon;
    }

    /** Soft-tinted rounded square icon tile used inside grouped Settings rows. */
    static Drawable badgedTile(Context context, String glyph, int tintColor, int surfaceColor, int surfaceAlpha) {
        return new BadgedTileDrawable(context, glyph, tintColor, surfaceColor, surfaceAlpha);
    }

    static final class Icon extends Drawable {
        final String name;
        int color;
        boolean solid;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Path outline = new Path();
        private final Path ink = new Path();
        private final Path solidShape = new Path();
        private final Path solidOutline = new Path();
        private int alpha = 255;

        Icon(String name, int color, boolean solid) {
            this.name = name;
            this.color = color;
            this.solid = solid;
            build();
        }

        private void build() {
            outline.reset();
            ink.reset();
            solidShape.reset();
            solidOutline.reset();
            solidShape.setFillType(Path.FillType.EVEN_ODD);
            switch (name) {
                case "window" -> {
                    Path back = new Path();
                    back.moveTo(7.3f, 3.2f);
                    back.lineTo(17.5f, 3.2f);
                    back.quadTo(20.8f, 3.2f, 20.8f, 6.5f);
                    back.lineTo(20.8f, 16.5f);
                    outline.addPath(back);
                    solidOutline.addPath(back);
                    Path front = new Path();
                    front.addRoundRect(new RectF(3.2f, 6.6f, 17.6f, 21f), 3.1f, 3.1f, Path.Direction.CW);
                    outline.addPath(front);
                    outline.moveTo(3.5f, 11.2f);
                    outline.lineTo(17.3f, 11.2f);
                    ink.addCircle(6.3f, 8.9f, .55f, Path.Direction.CW);
                    solidShape.addPath(front);
                    solidShape.addRoundRect(new RectF(5.4f, 9.5f, 15.4f, 11f), .7f, .7f, Path.Direction.CW);
                }
                case "globe" -> {
                    outline.addCircle(12f, 12f, 9.2f, Path.Direction.CW);
                    outline.addOval(new RectF(8f, 2.8f, 16f, 21.2f), Path.Direction.CW);
                    outline.moveTo(2.8f, 12f);
                    outline.lineTo(21.2f, 12f);
                    solidShape.addCircle(12f, 12f, 9.4f, Path.Direction.CW);
                    Path meridian = new Path();
                    Path cut = new Path();
                    Path equator = new Path();
                    meridian.addOval(new RectF(8f, 4f, 16f, 20f), Path.Direction.CW);
                    Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
                    stroke.setStyle(Paint.Style.STROKE);
                    stroke.setStrokeWidth(1.4f);
                    stroke.getFillPath(meridian, cut);
                    equator.addRoundRect(new RectF(3.5f, 11.25f, 20.5f, 12.75f), .7f, .7f, Path.Direction.CW);
                    cut.op(equator, Path.Op.UNION);
                    solidShape.op(cut, Path.Op.DIFFERENCE);
                }
                case "settings" -> {
                    float[] points = new float[64];
                    int n = 0;
                    int[] offsets = {-18, -11, 11, 18};
                    for (int tooth = 0; tooth < 8; tooth++) {
                        for (int corner = 0; corner < 4; corner++) {
                            double angle = Math.toRadians(tooth * 45 + offsets[corner]);
                            float radius = corner == 0 || corner == 3 ? 8f : 10.2f;
                            points[n++] = 12f + (float) Math.cos(angle) * radius;
                            points[n++] = 12f + (float) Math.sin(angle) * radius;
                        }
                    }
                    roundedPolygon(outline, points);
                    solidShape.addPath(outline);
                    outline.addCircle(12f, 12f, 3.2f, Path.Direction.CW);
                    solidShape.addCircle(12f, 12f, 3.2f, Path.Direction.CW);
                }
                case "backup" -> {
                    outline.moveTo(7.3f, 9.6f);
                    outline.lineTo(5.4f, 9.6f);
                    outline.lineTo(3.5f, 12.4f);
                    outline.lineTo(3.5f, 18.4f);
                    outline.quadTo(3.5f, 20.5f, 5.6f, 20.5f);
                    outline.lineTo(18.4f, 20.5f);
                    outline.quadTo(20.5f, 20.5f, 20.5f, 18.4f);
                    outline.lineTo(20.5f, 12.4f);
                    outline.lineTo(18.6f, 9.6f);
                    outline.lineTo(16.7f, 9.6f);
                    outline.moveTo(3.8f, 12.4f);
                    outline.lineTo(7.6f, 12.4f);
                    outline.moveTo(16.4f, 12.4f);
                    outline.lineTo(20.2f, 12.4f);
                    outline.moveTo(12f, 14f);
                    outline.lineTo(12f, 3.5f);
                    outline.moveTo(8.7f, 6.8f);
                    outline.lineTo(12f, 3.5f);
                    outline.lineTo(15.3f, 6.8f);
                    ink.addRoundRect(new RectF(9.5f, 16.7f, 14.5f, 18.1f), .7f, .7f, Path.Direction.CW);
                    solidShape.addRoundRect(new RectF(3.2f, 10.6f, 20.8f, 20.6f), 2.8f, 2.8f, Path.Direction.CW);
                    solidShape.addRoundRect(new RectF(8.6f, 14.6f, 15.4f, 16.6f), 1.0f, 1.0f, Path.Direction.CW);
                    solidOutline.moveTo(12f, 10.4f);
                    solidOutline.lineTo(12f, 3.2f);
                    solidOutline.moveTo(8.3f, 6.9f);
                    solidOutline.lineTo(12f, 3.2f);
                    solidOutline.lineTo(15.7f, 6.9f);
                }
                case "shield" -> {
                    outline.moveTo(12f, 2.8f);
                    outline.lineTo(19.6f, 6.0f);
                    outline.lineTo(19.1f, 13.6f);
                    outline.quadTo(18.2f, 18.8f, 12f, 21.4f);
                    outline.quadTo(5.8f, 18.8f, 4.9f, 13.6f);
                    outline.lineTo(4.4f, 6.0f);
                    outline.close();
                    solidShape.addPath(outline);
                    Path check = new Path();
                    check.moveTo(8.6f, 12.0f);
                    check.lineTo(11.1f, 14.5f);
                    check.lineTo(15.8f, 9.4f);
                    outline.addPath(check);
                    Paint cut = new Paint(Paint.ANTI_ALIAS_FLAG);
                    cut.setStyle(Paint.Style.STROKE);
                    cut.setStrokeWidth(2.1f);
                    cut.setStrokeCap(Paint.Cap.ROUND);
                    cut.setStrokeJoin(Paint.Join.ROUND);
                    Path checkCut = new Path();
                    cut.getFillPath(check, checkCut);
                    solidShape.op(checkCut, Path.Op.DIFFERENCE);
                }
                case "orbit" -> {
                    outline.addOval(new RectF(3.5f, 7f, 20.5f, 17f), Path.Direction.CW);
                    Matrix tilt = new Matrix();
                    tilt.setRotate(-30f, 12f, 12f);
                    outline.transform(tilt);
                    ink.addCircle(12f, 12f, 1.8f, Path.Direction.CW);
                    ink.addCircle(19.36f, 7.75f, 1.65f, Path.Direction.CW);
                }
                case "lock" -> {
                    outline.addRoundRect(new RectF(5f, 10.5f, 19f, 20.8f), 2.8f, 2.8f, Path.Direction.CW);
                    outline.moveTo(8f, 10.5f);
                    outline.lineTo(8f, 7.5f);
                    outline.cubicTo(8f, 4.6f, 16f, 4.6f, 16f, 7.5f);
                    outline.lineTo(16f, 10.5f);
                    ink.addCircle(12f, 15.2f, 1.25f, Path.Direction.CW);
                }
                case "sliders" -> {
                    outline.moveTo(4f, 7f);
                    outline.lineTo(20f, 7f);
                    outline.moveTo(4f, 12f);
                    outline.lineTo(20f, 12f);
                    outline.moveTo(4f, 17f);
                    outline.lineTo(20f, 17f);
                    ink.addCircle(9f, 7f, 2.1f, Path.Direction.CW);
                    ink.addCircle(15.5f, 12f, 2.1f, Path.Direction.CW);
                    ink.addCircle(10.5f, 17f, 2.1f, Path.Direction.CW);
                    solidShape.addRoundRect(new RectF(3.2f, 3.2f, 20.8f, 20.8f), 4.6f, 4.6f, Path.Direction.CW);
                    Path cutouts = new Path();
                    cutouts.addRoundRect(new RectF(6.2f, 7.6f, 17.8f, 9.2f), .8f, .8f, Path.Direction.CW);
                    cutouts.addRoundRect(new RectF(6.2f, 14.8f, 17.8f, 16.4f), .8f, .8f, Path.Direction.CW);
                    cutouts.addCircle(9.8f, 8.4f, 2.0f, Path.Direction.CW);
                    cutouts.addCircle(14.6f, 15.6f, 2.0f, Path.Direction.CW);
                    solidShape.op(cutouts, Path.Op.DIFFERENCE);
                }
                case "layers" -> {
                    outline.moveTo(4.3f, 7.1f);
                    outline.lineTo(11.2f, 3.7f);
                    outline.quadTo(12f, 3.3f, 12.8f, 3.7f);
                    outline.lineTo(19.7f, 7.1f);
                    outline.quadTo(20.5f, 7.7f, 19.7f, 8.3f);
                    outline.lineTo(12.8f, 11.7f);
                    outline.quadTo(12f, 12.1f, 11.2f, 11.7f);
                    outline.lineTo(4.3f, 8.3f);
                    outline.quadTo(3.5f, 7.7f, 4.3f, 7.1f);
                    outline.close();
                    outline.moveTo(3.8f, 12f);
                    outline.lineTo(11.2f, 15.8f);
                    outline.quadTo(12f, 16.2f, 12.8f, 15.8f);
                    outline.lineTo(20.2f, 12f);
                    outline.moveTo(3.8f, 16.4f);
                    outline.lineTo(11.2f, 20.2f);
                    outline.quadTo(12f, 20.6f, 12.8f, 20.2f);
                    outline.lineTo(20.2f, 16.4f);
                }
                case "plus" -> {
                    outline.moveTo(5.5f, 12f);
                    outline.lineTo(18.5f, 12f);
                    outline.moveTo(12f, 5.5f);
                    outline.lineTo(12f, 18.5f);
                }
                case "back" -> {
                    outline.moveTo(14.8f, 5.2f);
                    outline.lineTo(8.0f, 12.0f);
                    outline.lineTo(14.8f, 18.8f);
                }
                case "chevron-right" -> {
                    outline.moveTo(9.0f, 5.6f);
                    outline.lineTo(15.4f, 12.0f);
                    outline.lineTo(9.0f, 18.4f);
                }
                case "chevron-down" -> {
                    outline.moveTo(6.2f, 9.2f);
                    outline.lineTo(12.0f, 15.0f);
                    outline.lineTo(17.8f, 9.2f);
                }
                case "chevron-up" -> {
                    outline.moveTo(6.2f, 15.0f);
                    outline.lineTo(12.0f, 9.2f);
                    outline.lineTo(17.8f, 15.0f);
                }
                case "arrow-up-right" -> {
                    outline.moveTo(6.6f, 17.4f);
                    outline.lineTo(17.2f, 6.8f);
                    outline.moveTo(9.2f, 6.8f);
                    outline.lineTo(17.2f, 6.8f);
                    outline.lineTo(17.2f, 14.8f);
                }
                case "check" -> {
                    outline.moveTo(5.5f, 12.4f);
                    outline.lineTo(10.0f, 16.9f);
                    outline.lineTo(18.8f, 7.2f);
                }
                case "alert" -> {
                    outline.moveTo(12f, 5.5f);
                    outline.lineTo(12f, 14.2f);
                    ink.addCircle(12f, 17.8f, 1.15f, Path.Direction.CW);
                }
                case "node" -> {
                    outline.moveTo(9.6f, 9.4f);
                    outline.lineTo(5f, 5.5f);
                    outline.moveTo(14.4f, 9.4f);
                    outline.lineTo(19f, 5.5f);
                    outline.moveTo(12f, 15.1f);
                    outline.lineTo(12f, 19.5f);
                    outline.addCircle(12f, 11.8f, 3.3f, Path.Direction.CW);
                    ink.addCircle(5f, 5.5f, 2f, Path.Direction.CW);
                    ink.addCircle(19f, 5.5f, 2f, Path.Direction.CW);
                    ink.addCircle(12f, 19.5f, 2f, Path.Direction.CW);
                }
                case "download" -> {
                    outline.moveTo(12f, 3.2f);
                    outline.lineTo(12f, 15.3f);
                    outline.moveTo(7.5f, 10.8f);
                    outline.lineTo(12f, 15.3f);
                    outline.lineTo(16.5f, 10.8f);
                    outline.moveTo(3.4f, 15f);
                    outline.lineTo(3.4f, 18.6f);
                    outline.quadTo(3.4f, 21f, 5.8f, 21f);
                    outline.lineTo(18.2f, 21f);
                    outline.quadTo(20.6f, 21f, 20.6f, 18.6f);
                    outline.lineTo(20.6f, 15f);
                }
                default -> {
                    outline.addCircle(12f, 12f, 7.5f, Path.Direction.CW);
                }
            }
        }

        private static void roundedPolygon(Path path, float[] points) {
            int count = points.length / 2;
            path.moveTo((points[0] + points[points.length - 2]) / 2f,
                    (points[1] + points[points.length - 1]) / 2f);
            for (int i = 0; i < count; i++) {
                int next = (i + 1) % count;
                path.quadTo(points[2 * i], points[2 * i + 1],
                        (points[2 * i] + points[2 * next]) / 2f,
                        (points[2 * i + 1] + points[2 * next + 1]) / 2f);
            }
            path.close();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            canvas.save();
            canvas.translate(b.left, b.top);
            canvas.scale(b.width() / 24f, b.height() / 24f);
            paint.setColor(color);
            paint.setAlpha(Math.round(Color.alpha(color) * alpha / 255f));
            paint.setStrokeWidth(1.45f);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            if (solid && !solidShape.isEmpty()) {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(solidShape, paint);
                if (!solidOutline.isEmpty()) {
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth("backup".equals(name) ? 2.0f : 1.55f);
                    canvas.drawPath(solidOutline, paint);
                }
            } else {
                canvas.drawPath(outline, paint);
                if (!ink.isEmpty()) {
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawPath(ink, paint);
                }
            }
            canvas.restore();
        }

        @Override
        public void setAlpha(int value) {
            alpha = Math.max(0, Math.min(255, value));
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static final class BadgedTileDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Icon glyph;
        private final float radius;
        private final float inset;
        private final int surfaceColor;
        private final int surfaceAlpha;
        private final boolean dark;
        private final RectF rect = new RectF();

        BadgedTileDrawable(Context context, String glyphName, int tintColor, int surfaceColor, int surfaceAlpha) {
            this.glyph = new Icon(glyphName, tintColor, false);
            this.radius = UiTheme.dp(context, 9f);
            this.inset = UiTheme.dp(context, 7.5f);
            this.surfaceColor = surfaceColor;
            this.surfaceAlpha = surfaceAlpha;
            this.dark = UiTheme.isDark(context);
            int size = UiTheme.dp(context, 32);
            setBounds(0, 0, size, size);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            rect.set(b);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(surfaceColor);
            paint.setAlpha(surfaceAlpha);
            canvas.drawRoundRect(rect, radius, radius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f, inset * .07f));
            paint.setColor(dark ? 0x22FFFFFF : ((glyph.color & 0x00FFFFFF) | 0x16000000));
            rect.inset(.5f, .5f);
            canvas.drawRoundRect(rect, Math.max(0f, radius - .5f), Math.max(0f, radius - .5f), paint);
            paint.setStyle(Paint.Style.FILL);
            int pad = Math.round(inset);
            glyph.setBounds(b.left + pad, b.top + pad, b.right - pad, b.bottom - pad);
            glyph.draw(canvas);
        }

        @Override
        public void setAlpha(int alpha) {
            glyph.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            glyph.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        @SuppressWarnings("deprecation")
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
