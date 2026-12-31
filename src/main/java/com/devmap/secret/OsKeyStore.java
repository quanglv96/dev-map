package com.devmap.secret;

import com.devmap.config.Trial;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * The OS key store of this machine (Windows Credential Manager, macOS Keychain, libsecret) through {@code git credential}, the same
 * credential manager DevMap already relies on for git (D-44). Each secret sits under a fake host ending in ".devmap.invalid", so it
 * never collides with a real git remote. A machine whose git keeps credentials in a plain file (helper "store") or has no helper is
 * refused instead of silently storing the secret in clear. Used by Jira tokens (PROMPT_JIRA) and the Telegram bot token (FR-188).
 */
@Component
public class OsKeyStore {

  public record Cred(String user, String secret) {
  }

  /** SD-21: a trial build keeps secrets in memory and never sees the real ones. */
  private final java.util.Map<String, Cred> pretend = new java.util.concurrent.ConcurrentHashMap<>();

  public Optional<Cred> load(String host) {
    if (Trial.on()) {
      return Optional.ofNullable(pretend.get(host));
    }
    Out o = git("fill", "protocol=https\nhost=" + host + "\n\n");
    if (o.code != 0) {
      return Optional.empty();
    }
    String user = field(o.text, "username");
    String secret = field(o.text, "password");
    return secret == null || secret.isEmpty() ? Optional.empty() : Optional.of(new Cred(user == null ? "" : user, secret));
  }

  public void save(String host, String user, String secret) {
    if (Trial.on()) {
      pretend.put(host, new Cred(user, secret));
      return;
    }
    String helper = git("config", null, "--get-all", "credential.helper").text.strip();
    if (helper.isEmpty() || List.of(helper.split("\\R")).stream().allMatch(h -> h.strip().startsWith("store"))) {
      throw new IllegalStateException("Máy này chưa có kho khóa của hệ điều hành cho git (credential.helper đang "
          + (helper.isEmpty() ? "trống" : "là \"store\", lưu token dạng chữ thường") + "). Cài Git Credential Manager rồi thử lại.");
    }
    remove(host);
    Out o = git("approve", "protocol=https\nhost=" + host + "\nusername=" + oneLine(user.isBlank() ? "token" : user)
        + "\npassword=" + oneLine(secret) + "\n\n");
    if (o.code != 0 || load(host).isEmpty()) {
      throw new IllegalStateException("Không lưu được token vào kho khóa của hệ điều hành");
    }
  }

  public void remove(String host) {
    if (Trial.on()) {
      pretend.remove(host);
      return;
    }
    git("reject", "protocol=https\nhost=" + host + "\n\n");
  }

  private static String oneLine(String s) {
    if (s.contains("\n") || s.contains("\r") || s.contains("\0")) {
      throw new IllegalArgumentException("Tên/token không được xuống dòng");
    }
    return s.strip();
  }

  private static String field(String text, String name) {
    for (String line : text.split("\\R")) {
      if (line.startsWith(name + "=")) {
        return line.substring(name.length() + 1);
      }
    }
    return null;
  }

  private record Out(int code, String text) {
  }

  private static Out git(String op, String input) {
    return git("credential", input, op);
  }

  /** Never interactive: no window, no terminal prompt, no provider probing over the network for the fake host. */
  private static Out git(String cmd, String input, String... args) {
    List<String> argv = new ArrayList<>(List.of("git", "-c", "credential.interactive=false", "-c", "core.askPass=", cmd));
    argv.addAll(List.of(args));
    try {
      ProcessBuilder pb = new ProcessBuilder(argv);
      pb.environment().put("GCM_INTERACTIVE", "never");
      pb.environment().put("GCM_PROVIDER", "generic");
      pb.environment().put("GIT_TERMINAL_PROMPT", "0");
      pb.environment().remove("GIT_ASKPASS");
      pb.environment().remove("SSH_ASKPASS");
      pb.redirectError(ProcessBuilder.Redirect.DISCARD);
      Process p = pb.start();
      try (OutputStream in = p.getOutputStream()) {
        if (input != null) {
          in.write(input.getBytes(StandardCharsets.UTF_8));
        }
      }
      String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      if (!p.waitFor(30, TimeUnit.SECONDS)) {
        p.destroyForcibly();
        return new Out(-1, "");
      }
      return new Out(p.exitValue(), out);
    } catch (IOException e) {
      return new Out(-1, "");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Out(-1, "");
    }
  }
}
