package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/** D-107. */
class ExcelTextTest {

  static byte[] workbook(Workbook wb) throws IOException {
    try (wb; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      Sheet s = wb.createSheet("Yêu cầu");
      row(s, 0, "Danh sách yêu cầu");
      row(s, 2, "Mã", "Mô tả", "Ngày", "Tổng");
      Row r = row(s, 3, "YC-1", "Hoàn tiền\nkhi huỷ đơn");
      CellStyle date = wb.createCellStyle();
      date.setDataFormat(wb.createDataFormat().getFormat("dd/mm/yyyy"));
      r.createCell(2).setCellValue(LocalDate.of(2026, 4, 3));
      r.getCell(2).setCellStyle(date);
      r.createCell(3).setCellFormula("1+2");
      wb.getCreationHelper().createFormulaEvaluator().evaluateAll();
      Sheet env = wb.createSheet("Môi trường");
      row(env, 0, "Server", "Mật khẩu");
      row(env, 1, "db", "P@ss0rd99");
      row(env, 2, "api_key", "abc12345");
      row(env, 3, "password", "varchar(50)");
      wb.setSheetHidden(1, true);
      wb.createSheet("Rỗng");
      wb.write(out);
      return out.toByteArray();
    }
  }

  private static Row row(Sheet s, int n, String... values) {
    Row r = s.createRow(n);
    for (int i = 0; i < values.length; i++) {
      r.createCell(i).setCellValue(values[i]);
    }
    return r;
  }

  @Test
  void rowsBecomeLinesInBothFormats() throws IOException {
    for (Workbook wb : new Workbook[] {new XSSFWorkbook(), new HSSFWorkbook()}) {
      assertThat(ExcelText.read(workbook(wb)).split("\n")).containsExactly(
          "Excel, 3 sheet: Yêu cầu (dòng 2-4); Môi trường [ẩn] (dòng 5-8); Rỗng (trống)",
          "Yêu cầu!1 | A=Danh sách yêu cầu",
          "Yêu cầu!3 | A=Mã | B=Mô tả | C=Ngày | D=Tổng",
          "Yêu cầu!4 | A=YC-1 | B=Hoàn tiền ⏎ khi huỷ đơn | C=2026-04-03 | D=3",
          "Môi trường!1 | A=Server | B=Mật khẩu",
          "Môi trường!2 | A=db | B=[MASKED_SECRET]",
          "Môi trường!3 | A=api_key | B=[MASKED_SECRET]",
          "Môi trường!4 | A=password | B=varchar(50)");
    }
  }

  @Test
  void brokenFileIsAClearError() {
    assertThatThrownBy(() -> ExcelText.read(new byte[] {1, 2, 3})).isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Không đọc được file Excel");
  }
}
