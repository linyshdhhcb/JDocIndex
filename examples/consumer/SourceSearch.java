import dev.docindex.rag.*;
import java.util.*;

/** Run with JDK 25 and docindex-rag. No network, credentials or database. */
public class SourceSearch {
    public static void main(String[] args) throws Exception {
        String manual = "Pump X12\n额定压力 001.50 bar";
        int start = manual.indexOf("额定");
        var source = new Passage(UUID.randomUUID(), "pump.txt", 7,
                new ChunkStrategy.Span(start, manual.length(), 0, manual.length()), manual);
        var plan = new SearchPlan(1, 5, .7, true, .95, 1);
        var result = plan.search(List.of(source), p -> p.revision() == 7, "pressure", List.of("压力"),
                allowed -> List.of(new Retrieval.Lane(1, new Bm25(allowed))), null).getFirst();
        var match = result.hit().passage();
        if (!match.text().equals("额定压力 001.50 bar") || !match.source().equals("pump.txt")
                || !result.parent().equals(manual) || !result.trace().getFirst().query().equals("压力"))
            throw new AssertionError("Source, expansion or formatting changed");
        System.out.println(match.source() + "@" + match.revision() + " " + match.text());
    }
}
