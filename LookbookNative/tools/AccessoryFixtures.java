// Run from the repository root using JDK 17+. This tool is outside the Android source sets.
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

class AccessoryFixtures {
    public static void main(String[] args) throws Exception {
        var root = Path.of("LookbookBackend/data/samples/verification/single_items");
        var target = Path.of("LookbookNative/app/src/test/resources/accessory-grids.bin");
        Files.createDirectories(target.getParent());
        try (var files = Files.walk(root)) {
            var photos = files.filter(p -> p.toString().endsWith(".jpg")).sorted().toList();
            if (photos.size() < 18) throw new IllegalStateException("Missing studio photos");
            try (var out = new DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(target)))) {
                out.writeInt(photos.size());
                for (var photo : photos) {
                    var source = ImageIO.read(photo.toFile());
                    if (source == null) throw new IllegalArgumentException(photo.toString());
                    var grid = new BufferedImage(48, 48, BufferedImage.TYPE_INT_RGB);
                    var g = grid.createGraphics();
                    try {
                        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                        g.drawImage(source, 0, 0, 48, 48, null);
                    } finally {
                        g.dispose();
                    }
                    out.writeUTF(photo.getFileName().toString());
                    out.writeBoolean(photo.getParent().getFileName().toString().equalsIgnoreCase("accessories"));
                    for (int pixel : grid.getRGB(0, 0, 48, 48, null, 0, 48)) out.writeInt(pixel);
                }
                System.out.println("Prepared " + photos.size() + " studio grids");
            }
        }
    }
}
