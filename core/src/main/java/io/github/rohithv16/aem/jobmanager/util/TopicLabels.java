package io.github.rohithv16.aem.jobmanager.util;

import java.util.Locale;

/**
 * Topic-to-label helpers shared by the service and the UI.
 */
public final class TopicLabels {

    private TopicLabels() {
    }

    public static String format(String topic) {
        if (topic == null || topic.isBlank()) {
            return "Unnamed job";
        }
        String segment = topic.contains("/") ? topic.substring(topic.lastIndexOf('/') + 1) : topic;
        String[] words = segment.split("[_\\-.]+");
        StringBuilder label = new StringBuilder();
        for (String word : words) {
            if (!word.isBlank()) {
                if (!label.isEmpty()) {
                    label.append(' ');
                }
                label.append(Character.toUpperCase(word.charAt(0)))
                        .append(word.substring(1).toLowerCase(Locale.ROOT));
            }
        }
        return label.isEmpty() ? topic : label.toString();
    }

    public static boolean matches(String pattern, String topic) {
        if (pattern == null || topic == null) {
            return false;
        }
        String cleaned = pattern.trim();
        if (cleaned.isEmpty()) {
            return false;
        }
        if (cleaned.endsWith("*")) {
            return topic.startsWith(cleaned.substring(0, cleaned.length() - 1));
        }
        return topic.equals(cleaned);
    }
}
