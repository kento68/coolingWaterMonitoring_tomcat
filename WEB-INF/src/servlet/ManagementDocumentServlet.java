package servlet;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import javax.servlet.ServletException;
import javax.servlet.annotation.MultipartConfig;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.Part;

/** 認証済み利用者へ管理資料を配信し、管理者による差し替えを受け付ける。 */
@WebServlet("/api/management-document")
@MultipartConfig(maxFileSize = 20 * 1024 * 1024, maxRequestSize = 21 * 1024 * 1024)
public final class ManagementDocumentServlet extends HttpServlet {
    private static final long serialVersionUID = 1L;

    /** 再配備で消えないTomcat外部領域を使い、公開ディレクトリへ直接保存しない。 */
    private Path document() {
        return Path.of(System.getProperty("cwm.documentsDir",
                Path.of(System.getProperty("catalina.base"), "cwm-documents").toString())).resolve("management.pdf");
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (Login.user(request) == null) {
            Login.fail(response, 401, "ログインが必要です。");
            return;
        }
        try (var pdf = Files.newInputStream(document())) {
            response.setContentType("application/pdf");
            response.setHeader("Content-Disposition", "inline; filename=management.pdf");
            pdf.transferTo(response.getOutputStream());
        } catch (java.nio.file.NoSuchFileException e) {
            Login.fail(response, 404, "管理資料は未登録です。");
        }
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        var user = Login.user(request);
        var session = request.getSession(false);
        if (user == null || !"管理者".equals(user.role()) || session == null
                || !(session.getAttribute("csrfToken") instanceof String token)
                || !token.equals(request.getHeader("X-CWM-CSRF"))) {
            Login.fail(response, 403, "管理者権限が必要です。");
            return;
        }

        Path staged = null;
        try {
            Part part = request.getPart("pdf");
            if (part == null || part.getSize() < 8) {
                Login.fail(response, 400, "PDFを選択してください。");
                return;
            }
            byte[] bytes;
            try (var stream = part.getInputStream()) {
                bytes = stream.readAllBytes();
            }
            String header = new String(bytes, 0, 5, StandardCharsets.US_ASCII);
            int tail = Math.max(0, bytes.length - 1024);
            if (!"%PDF-".equals(header)
                    || !new String(bytes, tail, bytes.length - tail, StandardCharsets.US_ASCII).stripTrailing().endsWith("%%EOF")) {
                Login.fail(response, 400, "有効なPDFファイルを指定してください。");
                return;
            }
            Path target = document();
            Files.createDirectories(target.getParent());
            staged = Files.createTempFile(target.getParent(), "management-", ".tmp");
            Files.write(staged, bytes);
            // 同じディレクトリで置換し、読込中に途中までのPDFが見えないようにする。
            Files.move(staged, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            response.setStatus(204);
        } catch (IllegalStateException | ServletException e) {
            Login.fail(response, 400, "20MB以内のPDFを指定してください。");
        } catch (IOException e) {
            getServletContext().log("CWM management document update failed", e);
            Login.fail(response, 503, "資料を保存できませんでした。");
        } finally {
            if (staged != null) Files.deleteIfExists(staged);
        }
    }
}
