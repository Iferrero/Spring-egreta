package com.example.demo.cvn;

import com.example.demo.cvn.mapper.CvnPureMapper;
import com.example.demo.cvn.mapper.PureMappingResult;
import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.PureEntityType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CvnPureMapperTest {

    private final CvnPureMapper mapper = new CvnPureMapper();

    @Test
    void mapsPublicationsToResearchOutput() {
        PureMappingResult res = mapper.map(item("060.010.010.000", "Publicaciones científicas", "Article"));
        assertThat(res.pureType()).isEqualTo(PureEntityType.RESEARCH_OUTPUT);
        assertThat(res.loadable()).isTrue();
    }

    @Test
    void mapsCompetitiveProjectsToProject() {
        PureMappingResult res = mapper.map(item("050.020.010.000", "Proyectos I+D+i", "Proyecto"));
        assertThat(res.pureType()).isEqualTo(PureEntityType.PROJECT);
        assertThat(res.loadable()).isTrue();
    }

    @Test
    void mapsConferencesSeminarsAndSocietiesToActivity() {
        assertThat(mapper.map(item("060.010.020.000", "Trabajos en congresos", "Ponencia")).pureType())
                .isEqualTo(PureEntityType.ACTIVITY);
        assertThat(mapper.map(item("030.040.000.000", "Actividad docente", "Seminario")).pureType())
                .isEqualTo(PureEntityType.ACTIVITY);
        assertThat(mapper.map(item("060.030.020.000", "Sociedades científicas", "SEIB")).pureType())
                .isEqualTo(PureEntityType.ACTIVITY);
    }

    @Test
    void mapsPrizesAndGrants() {
        assertThat(mapper.map(item("060.030.050.000", "Premios, menciones y distinciones", "Cum laude")).pureType())
                .isEqualTo(PureEntityType.PRIZE);
        assertThat(mapper.map(item("060.030.010.000", "Ayudas y becas obtenidas", "Beca ANID")).pureType())
                .isEqualTo(PureEntityType.AWARD);
        assertThat(mapper.map(item("060.030.030.000", "Consejos editoriales", "Revista X")).pureType())
                .isEqualTo(PureEntityType.ACTIVITY);
    }

    @Test
    void mapsPedagogicalDocsTechResultsThesisSupervisionAndCvSummaryPerEgretaConfig() {
        assertThat(mapper.map(item("030.070.000.000", "Publicaciones docentes", "Manual")).pureType())
                .isEqualTo(PureEntityType.RESEARCH_OUTPUT);
        assertThat(mapper.map(item("050.030.020.000", "Resultados tecnológicos", "Patente")).pureType())
                .isEqualTo(PureEntityType.RESEARCH_OUTPUT);
        assertThat(mapper.map(item("030.040.000.000", "Dirección de tesis", "Tesis doctoral")).pureType())
                .isEqualTo(PureEntityType.ACTIVITY);
        assertThat(mapper.map(item("070.010.000.000", "Resumen libre", "Trayectoria")).pureType())
                .isEqualTo(PureEntityType.PROFILE_ONLY);
    }

    @Test
    void mapsProfileAndEducationAsProfileOnly() {
        PureMappingResult res = mapper.map(item("020.010.010.000", "Formación académica", "Doctorado"));
        assertThat(res.pureType()).isEqualTo(PureEntityType.PROFILE_ONLY);
        assertThat(res.loadable()).isFalse();
    }

    private CvnItem item(String code, String sectionName, String title) {
        return new CvnItem("id-1", code, sectionName, title, List.of(), "2025", 2025,
                Map.of(), null, null, null, null, Map.of());
    }
}
