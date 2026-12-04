package moe.pentyum.evernight.agent.media;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class VisualIdentityLibraryTest {
    @Test void modelVariantsAndPerGroupFallback(@TempDir Path out) throws Exception {
        var library=new VisualIdentityLibrary(out);
        assertEquals(16,library.catalog().models().size());
        assertEquals("gpt",VisualIdentityLibrary.portraitModel("openai","GPT-6"));
        assertEquals("deepseek-flash",VisualIdentityLibrary.portraitModel("deepseek","DeepSeek-V4-Flash"));
        assertEquals("deepseek-pro",VisualIdentityLibrary.portraitModel("deepseek","DeepSeek-Pro"));
        assertNull(VisualIdentityLibrary.portraitModel("deepseek","DeepSeek"));
        assertNull(VisualIdentityLibrary.portraitModel("meta","Llama"));
        assertEquals("muse",VisualIdentityLibrary.portraitModel("meta","Muse"));
        library.create("night","星夜");
        assertEquals("default:gpt",library.resolve("night","gpt"));
        var png=new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4,8,BufferedImage.TYPE_INT_ARGB),"png",png);
        library.upload("night","gpt",png.toByteArray());
        assertEquals("night:gpt",library.resolve("night","gpt"));
        assertArrayEquals(png.toByteArray(),library.image("night:gpt").getContentAsByteArray());
        library.remove("night","gpt");
        assertTrue(library.image("night:gpt").getFilename().endsWith(".webp"));
    }
}
