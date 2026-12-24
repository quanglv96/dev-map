package com.devmap.agent;

import com.devmap.secret.SecretMasker;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.CellReference;

/**
 * D-107: an Excel workbook as text lines, so the line-based tools (read_reference, list_reference, get_snippet) work on it unchanged.
 * Line 1 lists the sheets and where each starts; then one line per non-empty row: {@code Sheet!5 | A=… | C=…}. Read only.
 */
final class ExcelText {

  /** ponytail: the whole workbook is held in memory and parsed on every call; POI's streaming reader if larger files are needed. */
  static final int MAX_BYTES = 10_000_000;

  private ExcelText() {
  }

  static boolean isExcel(String path) {
    return path.toLowerCase(Locale.ROOT).matches(".*\\.(xlsx|xlsm|xls)");
  }

  static String read(byte[] bytes) {
    if (bytes.length > MAX_BYTES) {
      throw new IllegalArgumentException("File Excel lớn hơn " + MAX_BYTES / 1_000_000 + " MB, nhờ PMO tách nhỏ");
    }
    try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
      DataFormatter fmt = new DataFormatter(Locale.US);
      fmt.setUseCachedValuesForFormulaCells(true);
      List<String> index = new ArrayList<>();
      List<String> lines = new ArrayList<>();
      for (int i = 0; i < wb.getNumberOfSheets(); i++) {
        Sheet sheet = wb.getSheetAt(i);
        int start = lines.size() + 2; // line 1 is the index
        addRows(sheet, fmt, lines);
        index.add(sheet.getSheetName() + (wb.getSheetVisibility(i) == SheetVisibility.VISIBLE ? "" : " [ẩn]")
            + (lines.size() + 2 == start ? " (trống)" : " (dòng " + start + "-" + (lines.size() + 1) + ")"));
      }
      return "Excel, " + index.size() + " sheet: " + String.join("; ", index) + "\n" + String.join("\n", lines);
    } catch (EncryptedDocumentException e) {
      throw new IllegalArgumentException("File Excel có mật khẩu, nhờ PMO lưu một bản không mật khẩu", e);
    } catch (IOException | RuntimeException e) {
      throw new IllegalArgumentException("Không đọc được file Excel: " + e.getMessage(), e);
    }
  }

  private static void addRows(Sheet sheet, DataFormatter fmt, List<String> lines) {
    Set<Integer> secretColumns = null; // decided by the header: the first row with 2 or more cells
    for (Row row : sheet) {
      StringBuilder sb = new StringBuilder();
      Set<Integer> labels = new HashSet<>();
      int cells = 0;
      boolean afterLabel = false;
      for (Cell cell : row) {
        String v = value(cell, fmt);
        if (v.isEmpty()) {
          continue;
        }
        int col = cell.getColumnIndex();
        boolean label = SecretMasker.isSecretLabel(v);
        // the masker only knows key=value on one text; in a sheet the key is the cell on the left or the column header
        boolean secret = (afterLabel || secretColumns != null && secretColumns.contains(col)) && SecretMasker.looksSecret(v);
        if (label) {
          labels.add(col);
        }
        afterLabel = label;
        cells++;
        sb.append(" | ").append(CellReference.convertNumToColString(col)).append('=').append(secret ? "[MASKED_SECRET]" : v);
        if (cell.getCellComment() != null) {
          sb.append(" (ghi chú: ").append(oneLine(cell.getCellComment().getString().getString())).append(')');
        }
      }
      if (cells > 0) {
        lines.add(sheet.getSheetName() + "!" + (row.getRowNum() + 1) + sb);
      }
      if (secretColumns == null && cells > 1) {
        secretColumns = labels;
      }
    }
  }

  /** What Excel shows, except dates: ISO, since a displayed 03/04 does not say which one is the month. */
  private static String value(Cell cell, DataFormatter fmt) {
    CellType type = cell.getCellType() == CellType.FORMULA ? cell.getCachedFormulaResultType() : cell.getCellType();
    if (type == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
      LocalDateTime t = cell.getLocalDateTimeCellValue();
      if (t != null) {
        return cell.getNumericCellValue() < 1 ? t.toLocalTime().toString()
            : t.toLocalTime().equals(LocalTime.MIDNIGHT) ? t.toLocalDate().toString() : t.toString();
      }
    }
    return oneLine(fmt.formatCellValue(cell));
  }

  private static String oneLine(String s) {
    return s.strip().replaceAll("\\s*\\R\\s*", " ⏎ ");
  }
}
