package com.example.demo.cvn;

import com.example.demo.cvn.model.CvnItem;
import com.example.demo.cvn.model.ParsedCvn;
import com.example.demo.cvn.parser.CvnParseException;
import com.example.demo.cvn.parser.CvnXmlParser;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CvnXmlParserTest {

    private final CvnXmlParser parser = new CvnXmlParser();

    @Test
    void parsesFecytCvnXmlProfileAndItems() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <cvn:CVN xmlns:cvn="http://codes.fecyt.es/cvn">
                  <cvn:CvnRootBean>
                    <cvn:CvnString>
                      <cvn:Code>000.010.000.010</cvn:Code>
                      <cvn:Value>Gedda Muñoz</cvn:Value>
                    </cvn:CvnString>
                    <cvn:CvnString>
                      <cvn:Code>000.010.000.020</cvn:Code>
                      <cvn:Value>Relmu</cvn:Value>
                    </cvn:CvnString>
                    <cvn:CvnString>
                      <cvn:Code>000.010.000.130</cvn:Code>
                      <cvn:Value>0000-0002-9747-3220</cvn:Value>
                    </cvn:CvnString>
                    <cvn:CvnItemBean>
                      <cvn:Code>060.010.010.000</cvn:Code>
                      <cvn:CvnString>
                        <cvn:Code>060.010.010.010</cvn:Code>
                        <cvn:Value>Predicting university dropout using machine learning</cvn:Value>
                      </cvn:CvnString>
                      <cvn:CvnString>
                        <cvn:Code>060.010.010.210</cvn:Code>
                        <cvn:Value>10.14201/eks.31711</cvn:Value>
                      </cvn:CvnString>
                      <cvn:CvnDateDayMonthYear>
                        <cvn:Code>060.010.010.140</cvn:Code>
                        <cvn:Value>2025-05-01T00:00:00Z</cvn:Value>
                      </cvn:CvnDateDayMonthYear>
                    </cvn:CvnItemBean>
                    <cvn:CvnItemBean>
                      <cvn:Code>050.020.010.000</cvn:Code>
                      <cvn:CvnString>
                        <cvn:Code>050.020.010.010</cvn:Code>
                        <cvn:Value>Identidad de aprendiz y trayectorias formativas</cvn:Value>
                      </cvn:CvnString>
                      <cvn:CvnString>
                        <cvn:Code>050.020.010.090</cvn:Code>
                        <cvn:Value>PID2022-140783NB-I00</cvn:Value>
                      </cvn:CvnString>
                      <cvn:CvnDateDayMonthYear>
                        <cvn:Code>050.020.010.140</cvn:Code>
                        <cvn:Value>2023-09-01</cvn:Value>
                      </cvn:CvnDateDayMonthYear>
                    </cvn:CvnItemBean>
                  </cvn:CvnRootBean>
                </cvn:CVN>
                """;

        ParsedCvn parsed = parser.parse(xml);
        assertThat(parsed.profile().fullName()).isEqualTo("Relmu Gedda Muñoz");
        assertThat(parsed.profile().orcid()).isEqualTo("0000-0002-9747-3220");
        assertThat(parsed.items()).hasSize(2);

        CvnItem pub = parsed.items().get(0);
        assertThat(pub.cvnSectionCode()).isEqualTo("060.010.010.000");
        assertThat(pub.title()).isEqualTo("Predicting university dropout using machine learning");
        assertThat(pub.identifiers()).containsEntry("doi", "10.14201/eks.31711");
        assertThat(pub.year()).isEqualTo(2025);

        CvnItem proj = parsed.items().get(1);
        assertThat(proj.cvnSectionCode()).isEqualTo("050.020.010.000");
        assertThat(proj.identifiers()).containsEntry("projectCode", "PID2022-140783NB-I00");
        assertThat(proj.year()).isEqualTo(2023);
    }

    @Test
    void rejectsXxePayload() {
        String xxeXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <CVN><title>&xxe;</title></CVN>
                """;
        assertThatThrownBy(() -> parser.parse(xxeXml))
                .isInstanceOf(CvnParseException.class);
    }

    @Test
    void avoidsDuplicatingNestedItemBeansAndExtractsNormalizedDoiUrlAndHandle() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <cvn:CVN xmlns:cvn="http://codes.fecyt.es/cvn">
                  <cvn:CvnRootBean>
                    <cvn:CvnItemBean>
                      <cvn:Code>060.010.010.000</cvn:Code>
                      <cvn:CvnString>
                        <cvn:Code>060.010.010.010</cvn:Code>
                        <cvn:Value>Outer Paper</cvn:Value>
                      </cvn:CvnString>
                      <cvn:CvnString>
                        <cvn:Code>060.010.010.210</cvn:Code>
                        <cvn:Value>Not a DOI note</cvn:Value>
                      </cvn:CvnString>
                      <cvn:CvnString>
                        <cvn:Code>060.010.010.220</cvn:Code>
                        <cvn:Value>https://doi.org/10.1234/abc.567</cvn:Value>
                      </cvn:CvnString>
                      <cvn:CvnString>
                        <cvn:Code>060.010.010.230</cvn:Code>
                        <cvn:Value>https://hdl.handle.net/10261/99999</cvn:Value>
                      </cvn:CvnString>
                      <cvn:CvnItemBean>
                        <cvn:Code>060.010.010.999</cvn:Code>
                        <cvn:CvnString>
                          <cvn:Code>060.010.010.010</cvn:Code>
                          <cvn:Value>Nested Sub-Bean</cvn:Value>
                        </cvn:CvnString>
                      </cvn:CvnItemBean>
                    </cvn:CvnItemBean>
                  </cvn:CvnRootBean>
                </cvn:CVN>
                """;
        ParsedCvn parsed = parser.parse(xml);
        assertThat(parsed.items()).hasSize(1);
        CvnItem item = parsed.items().get(0);
        assertThat(item.title()).isEqualTo("Outer Paper");
        assertThat(item.identifiers()).containsEntry("doi", "10.1234/abc.567");
        assertThat(item.identifiers()).containsEntry("handle", "https://hdl.handle.net/10261/99999");
    }

    @Test
    void parsesRealFecyt143TnsCvnSchema() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <tns:CVN xmlns:tns="http://cv.normalizado.org/cvn">
                  <Agent>
                    <Identification>
                      <PersonalIdentification>
                        <GivenName code="000.010.000.020"><Item>Relmu</Item></GivenName>
                        <FirstFamilyName code="000.010.000.010"><Item>Gedda</Item></FirstFamilyName>
                        <SecondFamilyName code="000.010.000.010"><Item>Muñoz</Item></SecondFamilyName>
                      </PersonalIdentification>
                      <ExternalPK>
                        <Type code="000.010.000.270"><Item>140</Item></Type>
                        <Code code="000.010.000.260"><Item>0000-0002-9747-3220</Item></Code>
                      </ExternalPK>
                    </Identification>
                  </Agent>
                  <CvnItem>
                    <CvnItemID>
                      <CVNPK><Item>050.020.010.000</Item></CVNPK>
                    </CvnItemID>
                    <Title>
                      <Name code="050.020.010.010"><Item>Acompanya'm: Programa de Orientación</Item></Name>
                    </Title>
                    <Entity>
                      <EntityName code="050.020.010.100"><Item>Departament d'Educació</Item></EntityName>
                    </Entity>
                    <Date>
                      <StartDate><MonthYear code="050.020.010.270"><Item>2023-09</Item></MonthYear></StartDate>
                    </Date>
                  </CvnItem>
                </tns:CVN>
                """;

        ParsedCvn parsed = parser.parse(xml);
        assertThat(parsed.profile().fullName()).isEqualTo("Relmu Gedda Muñoz");
        assertThat(parsed.profile().orcid()).isEqualTo("0000-0002-9747-3220");
        assertThat(parsed.items()).hasSize(1);
        CvnItem proj = parsed.items().get(0);
        assertThat(proj.cvnSectionCode()).isEqualTo("050.020.010.000");
        assertThat(proj.title()).isEqualTo("Acompanya'm: Programa de Orientación");
        assertThat(proj.year()).isEqualTo(2023);
    }

    @Test
    void translatesFecytSectionAndFieldCodesToSpanishLabels() {
        assertThat(com.example.demo.cvn.parser.CvnCodeDictionary.sectionName("060.030.050.000"))
                .isEqualTo("Premios, menciones y distinciones");
        assertThat(com.example.demo.cvn.parser.CvnCodeDictionary.sectionName("060.030.010.000"))
                .isEqualTo("Ayudas y becas obtenidas");
        assertThat(com.example.demo.cvn.parser.CvnCodeDictionary.sectionName("020.010.020.000"))
                .isEqualTo("Doctorados");
        assertThat(com.example.demo.cvn.parser.CvnCodeDictionary.fieldLabel("060.010.010.010"))
                .isEqualTo("Título");
        assertThat(com.example.demo.cvn.parser.CvnCodeDictionary.fieldLabel("050.020.010.100"))
                .isEqualTo("Entidad");
    }

    @Test
    void loadsOfficialEgretaCvnMappingConfigForReverseLookups() {
        var config = com.example.demo.cvn.mapper.EgretaCvnConfigLoader.loadDefault();
        assertThat(config.reverseLookup("CVN_PUBLICATION_A", "020"))
                .contains("/dk/atira/pure/researchoutput/researchoutputtypes/contributiontojournal/article");
        assertThat(config.reverseLookup("CVN_PRIZE_A", "010"))
                .contains("/dk/atira/pure/prize/prizetypes/prize/prize");
    }

    @Test
    void doesNotExtractIssnIsbnOrNumericTypeCodeAsTitleForEducationItems() {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <tns:CVN xmlns:tns="http://cv.normalizado.org/cvn">
                  <CvnItem>
                    <CvnItemID><CVNPK><Item>020.010.010.000</Item></CVNPK></CvnItemID>
                    <Title>
                      <Type code="020.010.010.010"><Item>160</Item></Type>
                      <Name code="020.010.010.030"><Item>Sociólogo y Licenciado en Sociología</Item></Name>
                    </Title>
                    <Quality>
                      <Type code="020.010.010.190"><Item>000</Item></Type>
                      <Others code="020.010.010.200"><Item>Primer ingreso a la carrera por puntaje en la prueba de la selectividad</Item></Others>
                    </Quality>
                  </CvnItem>
                </tns:CVN>
                """;
        ParsedCvn parsed = parser.parse(xml);
        assertThat(parsed.items()).hasSize(1);
        CvnItem item = parsed.items().get(0);
        assertThat(item.title()).isEqualTo("Sociólogo y Licenciado en Sociología");
        assertThat(item.identifiers()).doesNotContainKeys("issn", "isbn");
    }
}
