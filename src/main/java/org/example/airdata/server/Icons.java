package org.example.airdata.server;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/** App icon: a recovery-style ring on a dark tile, drawn at whatever size the home screen asks for. */
final class Icons {

    static final String SVG = """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">
              <rect width="100" height="100" rx="22" fill="#191919"/>
              <circle cx="50" cy="50" r="28" fill="none" stroke="#2c2c2c" stroke-width="10"/>
              <path d="M50 22 A28 28 0 1 1 25.75 64" fill="none" stroke="#0aac23" stroke-width="10" stroke-linecap="round"/>
            </svg>""";

    private Icons() {}

    static byte[] png(int size) {
        System.setProperty("java.awt.headless", "true");
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        double s = size / 100.0;
        g.setColor(new Color(0x191919));
        g.fill(new RoundRectangle2D.Double(0, 0, size, size, 44 * s, 44 * s)); // iOS masks corners itself
        g.setStroke(new BasicStroke((float) (10 * s), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(new Color(0x2c2c2c));
        g.draw(new Arc2D.Double(22 * s, 22 * s, 56 * s, 56 * s, 0, 360, Arc2D.OPEN));
        g.setColor(new Color(0x0aac23));
        g.draw(new Arc2D.Double(22 * s, 22 * s, 56 * s, 56 * s, 90, -240, Arc2D.OPEN));
        g.dispose();
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
