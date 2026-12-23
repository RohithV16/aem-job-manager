package io.github.rohithv16.aem.jobmanager.api.servlet;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P6-16: a queue name must never be evaluated as a spreadsheet formula. */
class QueueCsvServletTest {

    @Test
    void aFormulaPrefixIsNeutralised() {
        assertEquals("'=HYPERLINK(1)", QueueCsvServlet.csv("=HYPERLINK(1)"));
        assertEquals("\"'+SUM(1,2)\"", QueueCsvServlet.csv("+SUM(1,2)"));
        assertEquals("'-1", QueueCsvServlet.csv("-1"));
        assertEquals("'@cmd", QueueCsvServlet.csv("@cmd"));
    }

    @Test
    void anOrdinaryQueueNameIsUnchanged() {
        assertEquals("default", QueueCsvServlet.csv("default"));
        assertEquals("\"a,b\"", QueueCsvServlet.csv("a,b"));
    }

    @Test
    void boardNotesAreJoinedOnOneHeaderSafeBoundedLine() {
        assertEquals("one; two", QueueCsvServlet.notesHeader(List.of("one", "two")));
        assertNull(QueueCsvServlet.notesHeader(List.of(" ", "\t")));
        assertEquals("a b c", QueueCsvServlet.notesHeader(List.of("a\u2028b\u0085c")),
                "Unicode separators and C1 controls collapse like CR/LF");
        assertEquals("a b", QueueCsvServlet.notesHeader(List.of("a\u00A0b")));

        String header = QueueCsvServlet.notesHeader(List.of(
                "first\r\nsecond", "third\tnote", "x".repeat(700)));
        assertTrue(header.startsWith("first second; third note; "), header);
        assertTrue(header.length() <= 512, "header length " + header.length());
        assertTrue(header.endsWith("..."), header);
        assertFalse(header.contains("\r"), header);
        assertFalse(header.contains("\n"), header);
    }
}
