package in.aitradingsystem.marketdata;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class IndexConstituentCsvTest {
    private static final IndexConstituentCsv.Universe THREE = new IndexConstituentCsv.Universe("TEST", 3, 0);

    private static byte[] csv(String body) {
        return ("﻿Company Name,Industry,Symbol,Series,ISIN Code\r\n" + body).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void parsesOfficialListIncludingQuotedCommasAndBom() {
        var members = IndexConstituentCsv.parse(csv("""
                Aadhar Housing Finance Ltd.,Financial Services,AADHARHFC,EQ,INE883F01010
                "Mahindra & Mahindra, Ltd.",Automobile and Auto Components,M&M,EQ,INE101A01026
                Bajaj Auto Ltd.,Automobile and Auto Components,BAJAJ-AUTO,EQ,INE917I01010
                """), THREE);
        assertThat(members).extracting(IndexConstituentCsv.Member::tradingSymbol)
            .containsExactly("AADHARHFC-EQ", "M&M-EQ", "BAJAJ-AUTO-EQ");
        assertThat(members.get(1).companyName()).isEqualTo("Mahindra & Mahindra, Ltd.");
        assertThat(members.get(0).industry()).isEqualTo("Financial Services");
    }

    @Test
    void rejectsWrongMemberCountRatherThanApplyingPartialList() {
        assertThatThrownBy(() -> IndexConstituentCsv.parse(csv("""
                Alpha Ltd.,Financial Services,ALPHA,EQ,INE000A01010
                """), THREE)).isInstanceOf(MarketDataException.class).hasMessageContaining("expected 3");
    }

    @Test
    void rejectsUnsupportedSeriesInvalidSymbolsAndDuplicates() {
        assertThatThrownBy(() -> IndexConstituentCsv.parse(csv("""
                A Ltd.,X,AAA,XX,INE000A01010
                B Ltd.,X,BBB,EQ,INE000A01011
                C Ltd.,X,CCC,EQ,INE000A01012
                """), THREE)).hasMessageContaining("series");
        assertThatThrownBy(() -> IndexConstituentCsv.parse(csv("""
                A Ltd.,X,AA A,EQ,INE000A01010
                B Ltd.,X,BBB,EQ,INE000A01011
                C Ltd.,X,CCC,EQ,INE000A01012
                """), THREE)).hasMessageContaining("symbol");
        assertThatThrownBy(() -> IndexConstituentCsv.parse(csv("""
                A Ltd.,X,AAA,EQ,INE000A01010
                B Ltd.,X,AAA,EQ,INE000A01011
                C Ltd.,X,CCC,EQ,INE000A01012
                """), THREE)).hasMessageContaining("Duplicate");
    }

    @Test
    void preservesPublishedEquityAndReitSeries() {
        var members = IndexConstituentCsv.parse(csv("""
                A Ltd.,X,AAA,EQ,INE000A01010
                B Ltd.,X,BBB,BE,INE000A01011
                C Trust,X,CCC,RR,INE000A01012
                """), THREE);
        assertThat(members).extracting(IndexConstituentCsv.Member::tradingSymbol)
            .containsExactly("AAA-EQ", "BBB-BE", "CCC-RR");
    }

    @Test
    void retainsGenuineMembersAndExcludesOfficialCorporateActionPlaceholder() {
        var universe = new IndexConstituentCsv.Universe("MICROCAP250", 3, 1);
        var members = IndexConstituentCsv.parse(csv("""
                A Ltd.,X,AAA,EQ,INE000A01010
                B Ltd.,X,BBB,BE,INE000A01011
                C Ltd.,X,CCC,EQ,INE000A01012
                Dummy Inox Green Ltd.,Construction,DUMMYINXGN,EQ,DUM510W01014
                """), universe);
        assertThat(members).extracting(IndexConstituentCsv.Member::tradingSymbol)
            .containsExactly("AAA-EQ", "BBB-BE", "CCC-EQ");
    }

    @Test
    void rejectsMalformedNonPlaceholderIsinAndMismatchedDummyMarkers() {
        var universe = new IndexConstituentCsv.Universe("TEST", 1, 1);
        assertThatThrownBy(() -> IndexConstituentCsv.parse(csv("""
                A Ltd.,X,AAA,EQ,DUM510W01014
                """), universe)).hasMessageContaining("Invalid ISIN");
        assertThatThrownBy(() -> IndexConstituentCsv.parse(csv("""
                A Ltd.,X,DUMMYINXGN,EQ,DUM510W01014
                """), universe)).hasMessageContaining("Invalid ISIN");
        assertThatThrownBy(() -> IndexConstituentCsv.parse(csv("""
                Dummy Inox Green Ltd.,X,DUMMYINXGN,EQ,INE000A01010
                """), universe)).hasMessageContaining("Invalid ISIN");
    }

    @Test
    void rejectsDuplicatePlaceholdersAndTruncatedGenuineLists() {
        var universe = new IndexConstituentCsv.Universe("TEST", 3, 1);
        assertThatThrownBy(() -> IndexConstituentCsv.parse(csv("""
                A Ltd.,X,AAA,EQ,INE000A01010
                Dummy Inox Green Ltd.,X,DUMMYINXGN,EQ,DUM510W01014
                Dummy Inox Green Ltd.,X,DUMMYINXGN,EQ,DUM510W01014
                """), universe)).hasMessageContaining("Duplicate");
        assertThatThrownBy(() -> IndexConstituentCsv.parse(csv("""
                A Ltd.,X,AAA,EQ,INE000A01010
                Dummy Inox Green Ltd.,X,DUMMYINXGN,EQ,DUM510W01014
                """), universe)).hasMessageContaining("expected 3");
    }

    @Test
    void rejectsMissingColumns() {
        byte[] payload = "Company Name,Symbol,Series\nA,AAA,EQ\n".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> IndexConstituentCsv.parse(payload, THREE)).hasMessageContaining("industry");
    }

    @Test
    void mapsOnlyConstituentFamiliesToUniverses() {
        assertThat(IndexConstituentCsv.universeFor(OfficialMarketSourceFamily.NIFTY_MICROCAP250_CONSTITUENTS))
            .get().extracting(IndexConstituentCsv.Universe::code).isEqualTo("MICROCAP250");
        assertThat(IndexConstituentCsv.universeFor(OfficialMarketSourceFamily.NIFTY100_CONSTITUENTS))
            .get().extracting(IndexConstituentCsv.Universe::expectedMembers).isEqualTo(100);
        assertThat(IndexConstituentCsv.universeFor(OfficialMarketSourceFamily.INDIA_VIX_HISTORY)).isEmpty();
    }
}
