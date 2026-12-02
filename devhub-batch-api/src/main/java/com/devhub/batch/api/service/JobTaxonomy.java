package com.devhub.batch.api.service;

import java.util.Arrays;
import java.util.Locale;

/**
 * Single source of truth for the job-board branch taxonomy: the site /
 * system / function tree is derived from the job class package, never from
 * the task name.
 *
 * <p>Convention (segments AFTER the {@code com.devhub.batch.api.} prefix):
 *
 * <pre>
 *   com.devhub.batch.api.demo.DemoHelloJob        → site DEMO · system GEN    · function DemoHelloJob
 *   com.devhub.batch.api.AA.A0.AAA0_0100          → site AA   · system A0     · function AAA0_0100 (class name)
 *   com.devhub.batch.api.AA.A0.AAA0_0100.JobImpl  → site AA   · system A0     · function AAA0_0100 (package segment)
 *   com.devhub.batch.api.AA.A0.A1.AAA0_0100.JobImpl → site AA · system A0     · function A1/AAA0_0100 (deeper segments fold in)
 *   com.company.legacy.OldJob                     → site OTHER· system GEN    · function OldJob
 * </pre>
 *
 * <p>Rules:
 * <ul>
 *   <li>site = first package segment (upper-cased for display, {@code demo} → {@code DEMO});</li>
 *   <li>system = second package segment (upper-cased), {@code GEN} when absent;</li>
 *   <li>function = the third (and deeper) package segments joined by {@code "/"},
 *       or the class simple name when the job sits directly in the site/system package;</li>
 *   <li>anything outside the base package falls into the {@code OTHER} site bucket so
 *       legacy/foreign tasks still render instead of disappearing.</li>
 * </ul>
 *
 * <p>The parsed branch is returned inside {@link com.devhub.batch.api.dto.TaskDtos.TaskDto}
 * ({@code jobSite / jobSystem / jobFunction}) so the web app never re-implements
 * this rule — there is exactly one parser in the system.
 */
public final class JobTaxonomy {

    /** Root package every production job lives under. */
    public static final String BASE_PACKAGE = "com.devhub.batch.api";
    /** Bucket for jobs outside {@code com.devhub.batch.api} (or unmappable beanClass). */
    public static final String OTHER_SITE = "OTHER";
    /** System branch shown when the job has no second package segment. */
    public static final String GEN_SYSTEM = "GEN";

    /** Same code pattern TaskJob uses for the OTel batch_code label. */
    private static final String FUNCTION_CODE_RE = "^[A-Z]{2}[A-Z0-9_]{3,64}$";

    /** site → system → function branch of a job class (site/system never null). */
    public record JobBranch(String site, String system, String function) {}

    private JobTaxonomy() {}

    /** Parses a BEAN_CLASS FQN into its board branch. Never returns null. */
    public static JobBranch parse(String beanClass) {
        if (beanClass == null || beanClass.isBlank()) {
            return new JobBranch(OTHER_SITE, GEN_SYSTEM, null);
        }
        String fqn = beanClass.trim();
        if (!withinBasePackage(fqn)) {
            return outside(fqn);
        }
        String[] segments = fqn.substring(BASE_PACKAGE.length() + 1).split("\\.");
        // Last segment is always the class name; everything before it is package.
        int packageCount = segments.length - 1;
        if (packageCount <= 0) {
            // Class directly under com.devhub.batch.api — no site segment.
            return outside(fqn);
        }
        String site = segments[0].toUpperCase(Locale.ROOT);
        String system = packageCount >= 2 ? segments[1].toUpperCase(Locale.ROOT) : GEN_SYSTEM;
        String function;
        if (packageCount >= 3) {
            // Segments beyond site/system fold into the function path (A0/A1 style).
            function = String.join("/", Arrays.copyOfRange(segments, 2, segments.length - 1));
        } else {
            function = segments[segments.length - 1];
        }
        return new JobBranch(site, system, function);
    }

    /**
     * Suggested FUNCTION_CODE for a new task of this job: the function package
     * segment when present (e.g. {@code AAA0_0100}), otherwise the class name
     * when it already looks like a code ({@code ZZA0_1300}). Returns null when
     * nothing code-like exists (e.g. {@code DemoHelloJob}) — the operator then
     * types one.
     */
    public static String suggestFunctionCode(String beanClass) {
        if (beanClass == null || beanClass.isBlank()) return null;
        String fqn = beanClass.trim();
        if (!withinBasePackage(fqn)) return null;
        String[] segments = fqn.substring(BASE_PACKAGE.length() + 1).split("\\.");
        int packageCount = segments.length - 1;
        String candidate;
        if (packageCount >= 3) {
            candidate = segments[segments.length - 2].toUpperCase(Locale.ROOT);
        } else {
            String className = segments[segments.length - 1];
            // Only auto-suggest an ALL-CAPS class name (AAA0_0100, ZZA0_1300) —
            // never mangle readable names like DemoHelloJob into DEMOHELLOJOB.
            if (!className.matches("^[A-Z][A-Z0-9_]*$")) return null;
            candidate = className;
        }
        return candidate.matches(FUNCTION_CODE_RE) ? candidate : null;
    }

    private static boolean withinBasePackage(String fqn) {
        return fqn.startsWith(BASE_PACKAGE + ".") && fqn.length() > BASE_PACKAGE.length() + 1;
    }

    private static JobBranch outside(String fqn) {
        String className = fqn.substring(fqn.lastIndexOf('.') + 1);
        return new JobBranch(OTHER_SITE, GEN_SYSTEM, className);
    }
}
