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
}
