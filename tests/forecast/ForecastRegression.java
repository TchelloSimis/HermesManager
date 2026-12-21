package br.com.tchello.pace;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

/** Run the original release's executable regression checks under Gradle. */
public final class ForecastRegression {
    private static final String[] ARGS = {};
    @Test public void counters() { CounterTest.main(ARGS); }
    @Test public void coldStart() { ColdStartV2.main(ARGS); }
    @Test public void early() { EarlyTest.main(ARGS); }
    @Test public void projection() { ProjectionTest.main(ARGS); }
    @Test public void hybrid() { HybridTest.main(ARGS); }
    @Test public void scale() { ScaleTest.main(ARGS); }
    @Test public void fiveHours() { FiveHourTest.main(ARGS); }
    @Test public void exportActivityQueries() throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try(PrintStream stream = new PrintStream(buf, true, "UTF-8")) {
            System.setOut(stream);
            Queries.main(ARGS);
        } finally { System.setOut(original); }
        assertEquals(128, buf.toString("UTF-8").lines().count());
        Files.write(Paths.get(System.getProperty("pace.queries")), buf.toByteArray());
    }
}
