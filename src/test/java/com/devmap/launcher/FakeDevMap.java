package com.devmap.launcher;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/** A process that behaves like `devmap serve` as far as the launcher sees it. Its jar says who it is; plan.txt what it does. */
public final class FakeDevMap {

  private FakeDevMap() {
  }

  public static void main(String[] args) throws Exception {
    Path home = Path.of(System.getProperty("devmap.home"));
    String name = new String(FakeDevMap.class.getResourceAsStream("/name.txt").readAllBytes());
    boolean trying = Boolean.getBoolean("devmap.trying");
    note(home, name + (trying ? " trying" : ""));
    if (name.equals("crash")) {
      System.out.println("Lỗi cố ý");
      System.exit(1);
    }
    FileChannel.open(home.resolve("serve.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE).lock();
    if (name.equals("silent") && trying) {
      Thread.sleep(120_000); // never opens a page; the launcher ends it
    }
    if (trying) {
      serve(home, name);
      note(home, name + " accepted");
    }
    List<String> plan = new ArrayList<>(Files.readAllLines(home.resolve("plan.txt")));
    String step = plan.remove(0);
    Files.write(home.resolve("plan.txt"), plan);
    if (step.startsWith("to:")) {
      Files.writeString(home.resolve("versions/request.properties"),
          "to=" + step.substring(3) + "\nfrom=goc-1\ntickets.shop=3\ninv.shop=0\n");
      System.exit(75);
    }
    System.exit(0);
  }

  private static void serve(Path home, String name) throws Exception {
    CountDownLatch accepted = new CountDownLatch(1);
    HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.createContext("/", x -> {
      boolean ok = "t0ken".equals(x.getRequestHeaders().getFirst("X-DevMap-Token"));
      String path = x.getRequestURI().getPath();
      byte[] body = (path.endsWith("/check") ? name.equals("blind") ? "khac 1 0" : "shop 3 0" : "page").getBytes();
      x.sendResponseHeaders(!ok ? 401 : name.equals("page500") ? 500 : 200, body.length);
      x.getResponseBody().write(body);
      x.close();
      if (path.endsWith("/accept")) {
        accepted.countDown();
      }
    });
    http.start();
    Files.writeString(home.resolve("serve.url"), "http://localhost:" + http.getAddress().getPort() + "/?token=t0ken\nbuild\n");
    accepted.await();
  }

  private static void note(Path home, String line) throws Exception {
    Files.writeString(home.resolve("starts.txt"), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
  }
}
