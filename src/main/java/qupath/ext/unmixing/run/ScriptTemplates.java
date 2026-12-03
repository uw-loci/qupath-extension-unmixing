/*
 * Copyright 2026 Regents of the University of Wisconsin-Madison
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package qupath.ext.unmixing.run;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders the bundled {@code templates/*.groovy.template} files: each {@code ${NAME}} is replaced
 * by its value. Pattern from fiber-analysis's {@code RunProvenance.writeRerunGroovy}.
 */
public final class ScriptTemplates {

    private static final String BASE = "/qupath/ext/unmixing/templates/";
    private static final Pattern TOKEN = Pattern.compile("\\$\\{([A-Z0-9_]+)}");

    private ScriptTemplates() {}

    /**
     * @param template file name under {@code templates/}
     * @param values token name to text
     * @throws IllegalStateException if a token has no value
     */
    public static String render(String template, Map<String, String> values) throws IOException {
        String body;
        try (InputStream in = ScriptTemplates.class.getResourceAsStream(BASE + template)) {
            if (in == null) {
                throw new IOException("Missing template " + template);
            }
            body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher m = TOKEN.matcher(body);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String v = values.get(m.group(1));
            if (v == null) {
                throw new IllegalStateException("Template " + template + " has no value for " + m.group(1));
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(v));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** @return a single-quoted Groovy string literal, ASCII only (other characters as unicode escapes) */
    public static String groovyString(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("'");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\'' -> sb.append("\\'");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '$' -> sb.append("\\$");
                default -> {
                    if (c < 0x20 || c > 0x7E) {
                        sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('\'').toString();
    }

    /** @return a Groovy map literal of strings, numbers and booleans, in the map's order */
    public static String groovyMap(Map<String, ?> map) {
        StringJoiner j = new StringJoiner(", ", "[", "]");
        for (Map.Entry<String, ?> e : map.entrySet()) {
            Object v = e.getValue();
            String lit;
            if (v instanceof Number || v instanceof Boolean) {
                lit = String.valueOf(v);
            } else if (v instanceof Collection<?> c) {
                lit = "[" + groovyList(c.stream().map(String::valueOf).toList()) + "]";
            } else {
                lit = groovyString(String.valueOf(v));
            }
            j.add(e.getKey() + ": " + lit);
        }
        return map.isEmpty() ? "[:]" : j.toString();
    }

    /** @return the items as comma-separated Groovy string literals */
    public static String groovyList(Collection<String> items) {
        StringJoiner j = new StringJoiner(", ");
        for (String s : items) {
            j.add(groovyString(s));
        }
        return j.toString();
    }
}
