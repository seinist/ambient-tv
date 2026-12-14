package com.ambient.tv.romm

import org.junit.Assert.*
import org.junit.Test

class RommCatalogPagePlanTest {
    @Test fun serverRowsDriveProgressEvenWhenTheServerUsesSmallerPages() {
        assertEquals(RommCatalogPagePlan(100, 100), rommCatalogPagePlan(0, 500, 50_000, 100, 700, false))
        assertEquals(RommCatalogPagePlan(200, 300), rommCatalogPagePlan(100, 500, 50_000, 200, 700, false))
        assertEquals(RommCatalogPagePlan(400, null), rommCatalogPagePlan(300, 500, 50_000, 400, 700, false))
    }

    @Test fun unknownTotalLegacyEmptyAndOversizedPagesRemainBounded() {
        assertEquals(RommCatalogPagePlan(500, 500), rommCatalogPagePlan(0, 500, 50_000, 500, null, false))
        assertEquals(RommCatalogPagePlan(499, null), rommCatalogPagePlan(0, 500, 50_000, 499, null, false))
        assertEquals(RommCatalogPagePlan(0, null), rommCatalogPagePlan(500, 500, 50_000, 0, 1000, false))
        assertEquals(RommCatalogPagePlan(50_000, null), rommCatalogPagePlan(0, 500, 50_000, 60_000, null, true))
        assertEquals(RommCatalogPagePlan(5, null), rommCatalogPagePlan(49_995, 5, 50_000, 900, 60_000, false))
        assertEquals(RommCatalogPagePlan(700, 700), rommCatalogPagePlan(0, 500, 50_000, 700, null, false))
    }
}
