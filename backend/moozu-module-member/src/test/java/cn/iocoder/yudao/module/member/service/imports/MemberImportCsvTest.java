package cn.iocoder.yudao.module.member.service.imports;

import cn.iocoder.yudao.module.member.service.imports.MemberImportCsv.Column;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** 老系统 CSV 解析：中英文表头、BOM、引号与换行、空行、行号；金额按币种小数位换算最小货币单位 */
class MemberImportCsvTest {

    private static MemberImportCsv.Parsed parse(String text) {
        return MemberImportCsv.parse(text.getBytes(StandardCharsets.UTF_8), 100);
    }

    @Test
    void parsesHeadersQuotesAndRowNumbers() {
        MemberImportCsv.Parsed p = parse("﻿mobile,姓名,备注,储值余额\r\n"
                + "13800000001,\"张, 三\",\"多\n行\",1.5\r\n"
                + "\n"
                + "13800000002,\"李\"\"四\",,\n");
        assertEquals(2, p.rows().size());
        assertEquals(java.util.List.of("备注"), p.unknownHeaders());
        MemberImportCsv.Row r1 = p.rows().get(0);
        assertEquals(2, r1.rowNo());
        assertEquals("13800000001", r1.get(Column.MOBILE));
        assertEquals("张, 三", r1.get(Column.NAME));
        assertEquals("1.5", r1.get(Column.SV_PRINCIPAL));
        // 引号内换行：第一条记录占两行，空行跳过，第二条数据的行号按记录计
        assertEquals("李\"四", p.rows().get(1).get(Column.NAME));
        assertEquals("", p.rows().get(1).get(Column.CARD_TYPE));
    }

    @Test
    void rejectsBadFiles() {
        assertThrows(IllegalArgumentException.class, () -> parse("姓名\n张三\n"));
        assertThrows(IllegalArgumentException.class, () -> parse("手机号,mobile\n1,2\n"));
        assertThrows(IllegalArgumentException.class, () -> parse("手机号\n\"未闭合\n"));
        assertThrows(IllegalArgumentException.class, () -> parse(""));
        StringBuilder big = new StringBuilder("手机号\n");
        for (int i = 0; i < 101; i++) {
            big.append("1380000").append(String.format("%04d", i)).append('\n');
        }
        assertThrows(MemberImportCsv.TooManyRowsException.class, () -> parse(big.toString()));
    }

    @Test
    void amountsUseCurrencyMinorUnits() {
        assertEquals(10050L, MemberImportCsv.amount("100.50", "CNY"));
        assertEquals(10050L, MemberImportCsv.amount("100.5", "CNY"));
        assertEquals(123456L, MemberImportCsv.amount("1,234.56", "CNY"));
        assertEquals(0L, MemberImportCsv.amount("", "CNY"));
        assertEquals(500L, MemberImportCsv.amount("500", "JPY"));
        assertThrows(IllegalArgumentException.class, () -> MemberImportCsv.amount("1.234", "CNY"));
        assertThrows(IllegalArgumentException.class, () -> MemberImportCsv.amount("1.5", "JPY"));
        assertThrows(IllegalArgumentException.class, () -> MemberImportCsv.amount("-1", "CNY"));
        assertThrows(IllegalArgumentException.class, () -> MemberImportCsv.amount("abc", "CNY"));
        assertThrows(IllegalArgumentException.class, () -> MemberImportCsv.amount("99999999999999999999", "CNY"));
    }

    @Test
    void numbersAndDates() {
        assertEquals(5, MemberImportCsv.positiveInt("5", "次数"));
        assertNull(MemberImportCsv.positiveInt("", "次数"));
        assertThrows(IllegalArgumentException.class, () -> MemberImportCsv.positiveInt("0", "次数"));
        assertThrows(IllegalArgumentException.class, () -> MemberImportCsv.positiveInt("x", "次数"));
        assertEquals(0L, MemberImportCsv.nonNegativeLong("", "积分"));
        assertThrows(IllegalArgumentException.class, () -> MemberImportCsv.nonNegativeLong("-3", "积分"));
        assertEquals(LocalDate.of(2027, 1, 31), MemberImportCsv.date("2027/01/31"));
        assertThrows(IllegalArgumentException.class, () -> MemberImportCsv.date("31-01-2027"));
    }

}
