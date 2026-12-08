package ai.researchworkspace.data.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class CsvProfileTest {
    static byte[] csv(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void profilesTypesMissingAndDistinct() throws Exception {
        var p = CsvProfile.profile(csv("group,yield,treated,note,blank\n"
                + "a,1.5,true,\"x, quoted\",\n"
                + "b,2,false,NA,\n"
                + "a,,TRUE,\"he said \"\"hi\"\"\",\n"));
        assertThat(p.rowCount()).isEqualTo(3);
        assertThat(p.delimiter()).isEqualTo(',');
        assertThat(p.columns()).extracting(CsvProfile.Column::type)
                .containsExactly("TEXT", "NUMBER", "BOOLEAN", "TEXT", "EMPTY");
        assertThat(p.columns().get(0).distinct()).isEqualTo(2);
        assertThat(p.columns().get(1).missing()).isEqualTo(1);
        assertThat(p.columns().get(3).missing()).isEqualTo(1);
        assertThat(p.columns().get(4).missing()).isEqualTo(3);
    }

    @Test
    void integersSemicolonsTabsCrlfAndBom() throws Exception {
        var semi = CsvProfile.profile(csv("﻿id;n\r\n1;10\r\n2;-3\r\n"));
        assertThat(semi.delimiter()).isEqualTo(';');
        assertThat(semi.columns()).extracting(CsvProfile.Column::name).containsExactly("id", "n");
        assertThat(semi.columns()).extracting(CsvProfile.Column::type).containsExactly("INTEGER", "INTEGER");
        assertThat(CsvProfile.profile(csv("a\tb\n1\t2\n")).delimiter()).isEqualTo('\t');
    }

    @Test
    void rejectsUnusableFiles() {
        assertThatThrownBy(() -> CsvProfile.profile(csv(""))).hasMessageContaining("empty");
        assertThatThrownBy(() -> CsvProfile.profile(csv("a,b\n"))).hasMessageContaining("no data rows");
        assertThatThrownBy(() -> CsvProfile.profile(csv("a,A\n1,2\n"))).hasMessageContaining("appears twice");
        assertThatThrownBy(() -> CsvProfile.profile(csv("a,\n1,2\n"))).hasMessageContaining("needs a name");
        assertThatThrownBy(() -> CsvProfile.profile(csv("a,b\n1,2,3\n"))).hasMessageContaining("Row 2 has 3");
        assertThatThrownBy(() -> CsvProfile.profile(csv("a\n\"open\n"))).hasMessageContaining("never closed");
        assertThatThrownBy(() -> CsvProfile.profile(new byte[] {'a', '\n', (byte) 0xff, '\n'}))
                .hasMessageContaining("UTF-8");
        assertThatThrownBy(() -> CsvProfile.profile(csv("a\n\0\n"))).hasMessageContaining("binary");
        assertThatThrownBy(() -> CsvProfile.profile(csv("c,".repeat(100) + "c\n")))
                .isInstanceOf(CsvProfile.Invalid.class);
    }

    @Test
    void policyAcceptsCsvOnly() {
        var ok = DataFilePolicy.check(new DataFilePolicy.Request("dir/Trial.CSV", 10L, "", "A".repeat(64)));
        assertThat(ok.filename()).isEqualTo("Trial.CSV");
        assertThat(ok.sha256()).isEqualTo("a".repeat(64));
        assertThatThrownBy(() -> DataFilePolicy.check(new DataFilePolicy.Request("t.xlsx", 10L, "text/csv",
                "a".repeat(64)))).hasFieldOrPropertyWithValue("status", 415);
        assertThatThrownBy(() -> DataFilePolicy.check(new DataFilePolicy.Request("t.csv", 10L, "application/pdf",
                "a".repeat(64)))).hasFieldOrPropertyWithValue("status", 415);
        assertThatThrownBy(() -> DataFilePolicy.check(new DataFilePolicy.Request("t.csv", DataFilePolicy.MAX_BYTES + 1,
                "text/csv", "a".repeat(64)))).hasFieldOrPropertyWithValue("status", 413);
        assertThatThrownBy(() -> DataFilePolicy.check(new DataFilePolicy.Request("t.csv", 0L, "text/csv",
                "a".repeat(64)))).hasFieldOrPropertyWithValue("status", 400);
    }
}
