package qupath.ext.unmixing.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RegionPlanTest {

    @Test
    void clipsBoundsToTheImage() {
        RegionPlan plan = RegionPlan.of(-10.5, 5.2, 40.0, 1000.0, 100, 200, 32);
        assertThat(plan).isEqualTo(new RegionPlan(0, 5, 30, 195, 32));
        assertThat(plan.problem()).isNull();
    }

    @Test
    void roundsOutwardSoPartialPixelsAreRead() {
        RegionPlan plan = RegionPlan.of(1.5, 2.5, 2.0, 2.0, 100, 100, 4);
        assertThat(plan).isEqualTo(new RegionPlan(1, 2, 3, 3, 4));
    }

    @Test
    void outsideTheImageIsEmpty() {
        RegionPlan plan = RegionPlan.of(150, 150, 10, 10, 100, 100, 4);
        assertThat(plan.isEmpty()).isTrue();
        assertThat(plan.problem()).contains("does not overlap");
    }

    @Test
    void refusesMoreThanTheSampleLimit() {
        // 4096 x 2048 x 32 = 2^28 samples: exactly at the limit
        assertThat(new RegionPlan(0, 0, 4096, 2048, 32).problem()).isNull();
        String problem = new RegionPlan(0, 0, 4096, 2049, 32).problem();
        assertThat(problem).contains("4096 x 2049 pixels x 32 channels").contains("limit 1.0 GiB");
    }
}
