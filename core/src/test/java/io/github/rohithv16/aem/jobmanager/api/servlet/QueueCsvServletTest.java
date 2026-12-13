package io.github.rohithv16.aem.jobmanager.api.servlet;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
