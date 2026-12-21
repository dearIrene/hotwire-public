package dev.moon.hotwire.ui.widgets;

import java.util.concurrent.ThreadLocalRandom;

public final class GlowTitle extends Part {
    private static final float LEAN = 6;

    private static final float SPARK_LEAST = 0.5f;
    private static final float SPARK_MORE = 1.5f;

    private final String text;

    private final String[] letters;
    private final int[] inks;
    private final EasedValue leanX = EasedValue.ofSpeed(4);
    private final EasedValue leanY = EasedValue.ofSpeed(4);
    private int scale = 3;
    private int screenWide;
    private int screenTall;
    private int sparkAt = -1;
    private int sparkX;
    private float nextSpark = SPARK_LEAST;
    private final Sparks sparks = new Sparks();

    public GlowTitle(String text) {
        this.text = text;
        this.letters = text.split("");
        this.inks = new int[this.letters.length];
    }

    public GlowTitle scale(int scale) {
        this.scale = scale;
        return this;
    }

    public GlowTitle sparking(char letter) {
        this.sparkAt = this.text.indexOf(letter);
        return this;
    }

    @Override
    public void measure(Canvas canvas, int room) {
        this.hugWidth = canvas.measureText(this.text) * this.scale;
        this.hugHeight = Text.HEIGHT * this.scale;
        if (this.sparkAt >= 0) {
            this.sparkX = canvas.measureText(this.text.substring(0, this.sparkAt)) * this.scale;
        }
    }

    @Override
    public void step(float dt) {
        double mouseX = Element.getScreenPointerX();
        double mouseY = Element.getScreenPointerY();

        boolean known = mouseX >= 0 && mouseY >= 0 && this.screenWide > 0 && this.screenTall > 0;
        float halfX = this.screenWide / 2f;
        float halfY = this.screenTall / 2f;
        this.leanX.to(known ? Math.clamp((float) (halfX - mouseX) / halfX, -1, 1) * LEAN : 0);
        this.leanY.to(known ? Math.clamp((float) (halfY - mouseY) / halfY, -1, 1) * LEAN : 0);
        this.leanX.step(dt);
        this.leanY.step(dt);
        this.nextSpark -= dt;
        if (this.sparkAt >= 0 && this.nextSpark <= 0) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            this.nextSpark = SPARK_LEAST + random.nextFloat() * SPARK_MORE;

            this.sparks.burst(this.sparkX, this.sparkX + this.scale, 0, 2 + random.nextInt(4));
        }
    }

    @Override
    protected void paint(Canvas canvas, float alpha) {
        int x = this.getX();
        int y = this.getY();
        this.screenWide = Math.min(canvas.getRight(), 1 << 16);
        this.screenTall = Math.min(canvas.getBottom(), 1 << 16);
        boolean glow = Element.isGlowing();
        canvas.pushScale(this.scale, x, y);

        float shadowX = x + 1 + (glow ? this.leanX.getValue() / this.scale : 0);
        float shadowY = y + 1 + (glow ? this.leanY.getValue() / this.scale : 0);
        int along = 0;
        for (int i = 0; i < this.letters.length; i++) {
            int wide = canvas.measureText(this.letters[i]);
            float middle = x + (along + wide / 2f) * this.scale;
            int ink = Colors.mix(Palette.ON, Palette.ACCENT, Palette.waveAt(middle, y + Text.HEIGHT * this.scale / 2f));
            this.inks[i] = Colors.fade(glow ? ink : Colors.mix(0xFF000000, ink, 0.6f), alpha);
            along += wide;
        }
        canvas.drawLetters(this.letters, shadowX, shadowY, this.inks, false);
        if (!glow) {
            canvas.drawTextFlat(this.text, x, y, Colors.fade(Palette.TEXT, alpha));
        }
        canvas.popScale();
        if (this.sparkAt >= 0) {
            canvas.pushShift(x, y);
            this.sparks.paint(canvas, alpha);
            canvas.popShift();
        }
    }
}
