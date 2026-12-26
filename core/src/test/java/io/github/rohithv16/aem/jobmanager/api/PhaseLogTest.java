package io.github.rohithv16.aem.jobmanager.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The phase line is a published contract: a producing bundle writes it, the console parses it. These
 * tests pin both directions, including the shapes that must NOT be treated as a phase.
 */
class PhaseLogTest {

    // --- writing ---------------------------------------------------------------------------------

    @Test
    void writesTheCanonicalLine() {
        assertEquals("Phase 1: PREPROCESSING", PhaseLog.line(1, "PREPROCESSING"));
        assertEquals("Phase 12: importing chunk 12 of 30", PhaseLog.line(12, "importing chunk 12 of 30"));
    }

    @Test
    void keepsAStageWithoutTextOnOneLine() {
        assertEquals("Phase 4", PhaseLog.line(4, ""));
        assertEquals("Phase 4", PhaseLog.line(4, null));
        assertEquals("Phase 4", PhaseLog.line(4, "   "));
    }

    @Test
    void foldsAMultiLineMessageOntoOneLine() {
        // A progress entry is a line. A stack trace pasted in must not become five cards.
        assertEquals("Phase 2: read 3 rows then commit", PhaseLog.line(2, "read 3 rows\nthen commit"));
        assertEquals("Phase 2: a b", PhaseLog.line(2, "a\r\nb"));
    }

    @Test
    void refusesAPhaseBelowOne() {
        // Phase 0 would sort before every real stage, and a card numbered 0 is not a stage.
        assertThrows(IllegalArgumentException.class, () -> PhaseLog.line(0, "nothing"));
        assertThrows(IllegalArgumentException.class, () -> PhaseLog.line(-1, "nothing"));
    }

    // --- reading ---------------------------------------------------------------------------------

    @Test
    void readsBackWhatItWrote() {
        PhaseLog.Parsed parsed = PhaseLog.parse(PhaseLog.line(3, "POSTPROCESSING — 9 of 9"))
                .orElseThrow();
        assertEquals(3, parsed.number());
        assertEquals("POSTPROCESSING — 9 of 9", parsed.text());
    }

    @Test
    void acceptsTheSeparatorsAndCasingAPersonWillType() {
        assertEquals(2, PhaseLog.parse("Phase 2 - loading the delta").orElseThrow().number());
        assertEquals("loading the delta",
                PhaseLog.parse("Phase 2 - loading the delta").orElseThrow().text());
        assertEquals(5, PhaseLog.parse("phase 5: done").orElseThrow().number());
        assertEquals("done", PhaseLog.parse("PHASE 5 : done").orElseThrow().text());
        assertEquals("en dash", PhaseLog.parse("Phase 6 – en dash").orElseThrow().text());
        assertEquals("em dash", PhaseLog.parse("Phase 7 — em dash").orElseThrow().text());
        assertEquals(4, PhaseLog.parse("Phase 4").orElseThrow().number());
        assertEquals("", PhaseLog.parse("Phase 4").orElseThrow().text());
    }

    @Test
    void trimsTheLineButKeepsItForTheCardMessage() {
        PhaseLog.Parsed parsed = PhaseLog.parse("  Phase 8: trailing space   ").orElseThrow();
        assertEquals("Phase 8: trailing space", parsed.line());
        assertEquals("trailing space", parsed.text());
    }

    @Test
    void rejectsThingsThatAreNotPhases() {
        assertTrue(PhaseLog.parse(null).isEmpty());
        assertTrue(PhaseLog.parse("").isEmpty());
        assertTrue(PhaseLog.parse("Phases are 30 but logs are zero").isEmpty());
        assertTrue(PhaseLog.parse("Step 1 of 30").isEmpty());
        assertTrue(PhaseLog.parse("Phase").isEmpty());
        assertTrue(PhaseLog.parse("Phase abc: text").isEmpty());
        assertTrue(PhaseLog.parse("Phase 0: before the start").isEmpty());
        // Ten digits is not a phase number: the parser is bounded so a long line cannot backtrack.
        assertTrue(PhaseLog.parse("Phase 1234567890: too long").isEmpty());
        assertTrue(PhaseLog.parse("Phase 1st attempt").isEmpty(),
                "a number followed directly by letters is not a separator");
        assertTrue(PhaseLog.parse("Phase 12abc").isEmpty());
        assertFalse(PhaseLog.isPhaseLine("Started phase 2"));
    }

    @Test
    void isPhaseLineMatchesParse() {
        assertTrue(PhaseLog.isPhaseLine("Phase 1: PREPROCESSING"));
        assertTrue(PhaseLog.isPhaseLine(PhaseLog.line(9, "FINALIZE")));
        assertFalse(PhaseLog.isPhaseLine("phaseone"));
    }
}
