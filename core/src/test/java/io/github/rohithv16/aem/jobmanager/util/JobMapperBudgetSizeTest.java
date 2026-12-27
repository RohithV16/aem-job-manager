package io.github.rohithv16.aem.jobmanager.util;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JobMapperBudgetSizeTest {

    @Test
    void budgetSizeFastPathsPrimitivesAndFallsBackForContainers() throws Exception {
        Method budgetSize = JobMapper.class.getDeclaredMethod("budgetSize", Object.class);
        budgetSize.setAccessible(true);

        assertEquals(4, budgetSize.invoke(null, new Object[] { null }));
        assertEquals(4, budgetSize.invoke(null, Boolean.TRUE));
        assertEquals(5, budgetSize.invoke(null, Boolean.FALSE));
        assertEquals(2, budgetSize.invoke(null, 42));
        assertEquals(5, budgetSize.invoke(null, "abc"));
        assertEquals(Json.MAPPER.writeValueAsBytes("\"").length, budgetSize.invoke(null, "\""));
        assertEquals(Json.MAPPER.writeValueAsBytes("a\nb").length,
                budgetSize.invoke(null, "a\nb"));
        assertEquals(Json.MAPPER.writeValueAsBytes("trail\\").length,
                budgetSize.invoke(null, "trail\\"));
        assertEquals(5, budgetSize.invoke(null, Double.NaN));
        assertEquals(10, budgetSize.invoke(null, Double.POSITIVE_INFINITY));
        assertEquals(11, budgetSize.invoke(null, Float.NEGATIVE_INFINITY));
        assertTrue((int) budgetSize.invoke(null, Map.of("k", "v")) > 4);
    }

    @Test
    void budgetSizeHandlesSurrogatePairsAndLoneSurrogatesLikeJson() throws Exception {
        Method budgetSize = JobMapper.class.getDeclaredMethod("budgetSize", Object.class);
        budgetSize.setAccessible(true);
        String loneHigh = String.valueOf((char) 0xD800);
        String loneLow = String.valueOf((char) 0xDC00);

        for (String value : List.of(loneHigh, "a" + loneHigh + "b", loneLow, "😀")) {
            int expected = Json.MAPPER.writeValueAsString(value)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            assertEquals(expected, budgetSize.invoke(null, value), value);
        }
    }
}
