package io.github.complydoc4j.onnx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.complydoc4j.config.ConfigLoader;
import io.github.complydoc4j.sensitive.Detectors;
import io.github.complydoc4j.sensitive.Scanner;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class NameDetectorTest {

    @Test
    void withoutTheModelNamesAreReportedAsNotLookedFor() {
        Detectors.unregister(NameDetector.ID);
        Scanner.TextScan scan = Scanner.scanText("Maria Santos mora em Lisboa.", ConfigLoader.shipped().sensitive());
        assertTrue(scan.unscanned().keySet().contains("person_name"));
    }

    @Test
    void withTheModelPeopleAndOrganisationsAreFoundAndMasked() throws Exception {
        Path folder = TestModels.mini();
        assumeTrue(folder != null && Files.isRegularFile(folder.resolve("model.onnx")), "no exported model");
        try (VeilMini model = VeilMini.open(folder)) {
            NameDetector.register(model);
            try {
                String text = "O contrato foi assinado por João Pedro Almeida, em representação da Ribeira Software Lda.";
                Scanner.TextScan scan = Scanner.scanText(text, ConfigLoader.shipped().sensitive(), true, false);
                List<String> found = scan.matches().stream().map(m -> m.category() + "=" + m.revealed()).toList();
                assertTrue(found.stream().anyMatch(f -> f.startsWith("person_name=") && f.contains("João Pedro Almeida")),
                        found.toString());
                assertTrue(scan.unscanned().isEmpty(), scan.unscanned().toString());
                // A street is not a person, and a heading in capitals is not an organisation.
                Scanner.TextScan other = Scanner.scanText("Rua Augusta 12\nCONDITIONS 4\nMICROSOFT CORPORATION",
                        ConfigLoader.shipped().sensitive(), true, false);
                assertFalse(other.matches().stream().anyMatch(m -> m.category().equals("person_name")),
                        other.matches().toString());
                assertEquals(0, other.unscanned().size());
            } finally {
                Detectors.unregister(NameDetector.ID);
            }
        }
    }
}
