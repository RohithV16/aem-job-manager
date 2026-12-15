package io.github.rohithv16.aem.jobmanager.api.support;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CsvTest {

    @Test
    void formulaCellsAreNeutralisedIncludingLeadingWhitespaceAndNewlines() {
        assertEquals("'=1+1", Csv.cell("=1+1"));
        assertEquals("'+1", Csv.cell("+1"));
        assertEquals("'-1", Csv.cell("-1"));
        assertEquals("'@cmd", Csv.cell("@cmd"));
        assertEquals("'\t=1", Csv.cell("\t=1"));
        assertEquals("\"'\r=1\"", Csv.cell("\r=1"));
        assertEquals("\"'\n=1\"", Csv.cell("\n=1"));
        assertEquals("'  =1", Csv.cell("  =1"));
        assertEquals("' \t@cmd", Csv.cell(" \t@cmd"));
    }

    @Test
    void ordinaryCellsAreNotNeutralisedAndStillQuotedWhenNeeded() {
        assertEquals("", Csv.cell(null));
        assertEquals("text", Csv.cell("text"));
        assertEquals("  text", Csv.cell("  text"));
        assertEquals("\"a,b\"", Csv.cell("a,b"));
        assertEquals("\"a\"\"b\"", Csv.cell("a\"b"));
        assertEquals("   ", Csv.cell("   "));
        assertEquals("'\u00A0=1", Csv.cell("\u00A0=1"));
    }
}
