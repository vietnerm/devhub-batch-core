package com.devhub.batch.api.service;

import com.devhub.batch.api.service.JobTaxonomy.JobBranch;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The two canonical examples from the requirement spec plus the edge cases:
 *
 *   com.devhub.batch.api.demo.DemoHelloJob → site DEMO
 *   com.devhub.batch.api.AA.A0.AAA0_0100   → site AA · system A0 · function AAA0_0100
 */
class JobTaxonomyTest {

    @Test
    void demoJobLandsOnDemoSite() {
        JobBranch branch = JobTaxonomy.parse("com.devhub.batch.api.demo.DemoHelloJob");
        assertEquals("DEMO", branch.site());
        assertEquals("GEN", branch.system());
        assertEquals("DemoHelloJob", branch.function());
    }

    @Test
    void systemCodeExampleMapsToThreeBranches() {
        // Class named after the function code, sitting in the system package.
        JobBranch branch = JobTaxonomy.parse("com.devhub.batch.api.AA.A0.AAA0_0100");
        assertEquals("AA", branch.site());
        assertEquals("A0", branch.system());
        assertEquals("AAA0_0100", branch.function());
    }

    @Test
    void classInsideFunctionPackageUsesPackageSegment() {
        JobBranch branch = JobTaxonomy.parse("com.devhub.batch.api.AA.A0.AAA0_0100.JobImpl");
        assertEquals("AA", branch.site());
        assertEquals("A0", branch.system());
        assertEquals("AAA0_0100", branch.function());
    }

    @Test
    void deeperPackageFoldsIntoFunctionPath() {
        JobBranch branch = JobTaxonomy.parse("com.devhub.batch.api.AA.A0.A1.AAA0_0100.JobImpl");
        assertEquals("AA", branch.site());
        assertEquals("A0", branch.system());
        assertEquals("A1/AAA0_0100", branch.function());
    }

    @Test
    void lowercaseSegmentsAreUppercasedForSiteAndSystem() {
        JobBranch branch = JobTaxonomy.parse("com.devhub.batch.api.zz.a0.zza0_1302.SyncJob");
        assertEquals("ZZ", branch.site());
        assertEquals("A0", branch.system());
        assertEquals("zza0_1302", branch.function());
    }

    @Test
    void foreignPackageFallsIntoOtherBucket() {
        JobBranch branch = JobTaxonomy.parse("com.company.legacy.OldJob");
        assertEquals("OTHER", branch.site());
        assertEquals("GEN", branch.system());
        assertEquals("OldJob", branch.function());
    }

    @Test
    void classDirectlyUnderBasePackageHasNoSite() {
        JobBranch branch = JobTaxonomy.parse("com.devhub.batch.api.LonelyJob");
        assertEquals("OTHER", branch.site());
        assertEquals("GEN", branch.system());
        assertEquals("LonelyJob", branch.function());
    }

    @Test
    void blankBeanClassIsSafe() {
        assertEquals("OTHER", JobTaxonomy.parse(null).site());
        assertEquals("GEN", JobTaxonomy.parse("   ").system());
        assertNull(JobTaxonomy.parse("").function());
    }

    @Test
    void functionCodeSuggestionFromPackageSegment() {
        assertEquals("AAA0_0100",
                JobTaxonomy.suggestFunctionCode("com.devhub.batch.api.AA.A0.AAA0_0100.JobImpl"));
        assertEquals("ZZA0_1302",
                JobTaxonomy.suggestFunctionCode("com.devhub.batch.api.ZZ.A0.ZZA0_1302.DemoSyncOrdersJob"));
    }

    @Test
    void functionCodeSuggestionFromCodeLikeClassName() {
        assertEquals("AAA0_0100", JobTaxonomy.suggestFunctionCode("com.devhub.batch.api.AA.A0.AAA0_0100"));
    }

    @Test
    void readableClassNamesAreNotSuggestedAsCodes() {
        assertNull(JobTaxonomy.suggestFunctionCode("com.devhub.batch.api.demo.DemoHelloJob"));
        assertNull(JobTaxonomy.suggestFunctionCode("com.company.legacy.OldJob"));
        assertNull(JobTaxonomy.suggestFunctionCode(null));
    }
}
