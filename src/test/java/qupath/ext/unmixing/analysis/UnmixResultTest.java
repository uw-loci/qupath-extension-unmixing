package qupath.ext.unmixing.analysis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class UnmixResultTest {

    private static final String OK = "{\"names\": [\"EGFP\", \"mCherry\"], \"n_pixels\": 72, \"n_channels\": 32,"
            + " \"mean_abundance\": [12.5, 3.25], \"nan_pixels\": 1, \"relative_residual\": 0.02,"
            + " \"lumic_version\": \"0.1.0\"}";

    @Test
    void parsesAndOrdersMeasurements() {
        UnmixResult r = UnmixResult.parse(OK);
        assertThat(r.names()).containsExactly("EGFP", "mCherry");
        assertThat(r.lumicVersion()).isEqualTo("0.1.0");
        assertThat(List.copyOf(r.measurements().keySet()))
                .containsExactly(
                        "LUMIC: EGFP mean abundance",
                        "LUMIC: mCherry mean abundance",
                        "LUMIC: Relative residual",
                        "LUMIC: Unmixed pixels",
                        "LUMIC: Unresolved pixels");
        assertThat(r.measurements().get("LUMIC: mCherry mean abundance")).isEqualTo(3.25);
        assertThat(r.measurements().get("LUMIC: Unresolved pixels")).isEqualTo(1.0);
    }

    @Test
    void readsPythonNaN() {
        // Python's json.dumps writes NaN as a bare token
        String json = OK.replace("\"relative_residual\": 0.02", "\"relative_residual\": NaN")
                .replace("[12.5, 3.25]", "[NaN, 3.25]");
        UnmixResult r = UnmixResult.parse(json);
        assertThat(r.relativeResidual()).isNaN();
        assertThat(r.meanAbundance().get(0)).isNaN();
    }

    @Test
    void scriptErrorBecomesException() {
        assertThatThrownBy(() -> UnmixResult.parse("{\"error\": \"The region contains no pixels.\"}"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The region contains no pixels.");
    }

    @Test
    void mismatchedLengthsAreRejected() {
        assertThatThrownBy(() -> UnmixResult.parse(OK.replace("[12.5, 3.25]", "[12.5]")))
                .hasMessageContaining("1 abundances for 2 components");
    }
}
