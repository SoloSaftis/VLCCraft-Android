// SPDX-License-Identifier: GPL-2.0-or-later
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

class Banner {
    public static void main(String[] args) throws Exception {
        BufferedImage banner = new BufferedImage(320,180,BufferedImage.TYPE_INT_RGB);
        Graphics2D g = banner.createGraphics();
        g.setColor(new Color(0x1b1b1b));
        g.fillRect(0,0,320,180);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.drawImage(ImageIO.read(new File(args[0])),106,10,108,108,null);
        String title = args.length > 2 ? args[2] : "VLCCraft";
        g.setFont(new Font("SansSerif",Font.BOLD,args.length > 2 ? 26 : 32));
        g.setColor(new Color(0xe5e5e5));
        g.drawString(title,(320-g.getFontMetrics().stringWidth(title))/2,154);
        g.dispose();
        ImageIO.write(banner,"png",new File(args[1]));
    }
}
