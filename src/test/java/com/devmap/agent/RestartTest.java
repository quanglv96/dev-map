package com.devmap.agent;

import static org.assertj.core.api.Assertions.assertThat;

import com.devmap.orchestration.EventRepository;
import com.devmap.orchestration.Orchestrator;
import com.devmap.sync.SyncService.State;
import com.devmap.sync.SyncService.Status;
import com.devmap.sync.SyncService.SyncChanged;
import com.devmap.ticket.TaskService.Actor;
import com.devmap.ticket.TaskStatus;
import com.devmap.view.Recovery;
import com.devmap.view.TicketView;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

/** BRD §6.6: DevMap stops at a bad moment and starts again over the same folders (SYNC-42 → 44), or another machine moved on (46). */
class RestartTest {

  @TempDir
  Path tmp;

  final RoomFlowTest f = new RoomFlowTest();

  @BeforeEach
  void setUp() throws Exception {
    f.tmp = tmp;
    f.setUp();
  }

  /** New services over the same folders, as after a crash: everything that lived in memory is gone. */
  Recovery restart() {
    f.agents = new AgentService(f.tasks, f.dev, f.graphs, f.git, f.projects, f.context, f.tools, f.fake, new ChatRepository(), f.masker,
        f.publish, new MockEnvironment(), f.home, Runnable::run);
    f.mcp = new McpServer(f.agents, f.tools);
    f.sync = new Orchestrator(f.tasks, f.proposals, f.agents, f.dev, f.projects, new EventRepository(), Runnable::run);
    f.connect();
    return new Recovery(f.projects, f.tasks, f.agents, f.sync, f.views, f.otherMachine);
  }

  Path runtime() {
    return f.home.resolve("runtime/shop.json");
  }

  void ready(String id, String repo) {
    f.tasks.setRepos("shop", id, List.of(repo), Actor.PMO);
    f.tasks.transition("shop", id, "analysis", Actor.SA);
    f.tasks.writeDoc("shop", id, "plan.md", "# Plan\n\n- Bước 1: sửa " + id.replace("-", "") + ".java\n", Actor.SA);
    f.tasks.transition("shop", id, "wait_approval", Actor.SA);
    f.tasks.transition("shop", id, "ready", Actor.PMO);
  }

  @Test
  @DisplayName("SYNC-42 stopped while a session ran: no ghost \"working\", the PMO is told the ticket stands still")
  void aCutSessionIsNotRunning() throws Exception {
    String id = f.implementing("S-42");
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    Path chat = f.tasks.folder("shop", id).resolve("chat.json");
    Files.writeString(chat, Files.readString(chat).replaceFirst("\"state\"\\s*:\\s*\"done\"", "\"state\" : \"running\""));
    assertThat(Files.readString(chat)).contains("\"running\"");

    Recovery r = restart();
    assertThat(r.recover("shop")).isEmpty();
    assertThat(Files.readString(chat)).doesNotContain("\"running\"");
    TicketView v = f.views.get("shop", id);
    assertThat(v.activity()).isNull();
    assertThat(v.pmoItems()).extracting(TicketView.PmoItem::kind).containsExactly("stalled");
    assertThat(f.history(id)).contains("DevMap khởi động lại");

    String after = f.history(id);
    assertThat(r.recover("shop")).isEmpty();
    assertThat(f.history(id)).isEqualTo(after); // a second run finds nothing to correct
  }

  @Test
  @DisplayName("SYNC-43 BR-05 stopped with a queue and a quota wait: same order, same time; a time that has passed runs once")
  void queueAndSchedulesSurvive() throws Exception {
    String wait = f.implementing("S-43");
    f.fake.failures = 1;
    f.fake.failure = "Claude AI usage limit reached|9999999999";
    f.agents.answer("shop", wait, "dev", "Làm tiếp", false, true);
    String at = f.views.get("shop", wait).waitingUntil();
    int calls = f.fake.calls.size();

    restart().recover("shop");
    assertThat(f.views.get("shop", wait).waitingOn()).isEqualTo("quota");
    assertThat(f.views.get("shop", wait).waitingUntil()).isEqualTo(at);
    assertThat(f.fake.calls).hasSize(calls);

    // DevMap was off when the window reset
    Files.writeString(runtime(), Files.readString(runtime()).replaceAll("\"at\" : \\d+", "\"at\" : 1000"));
    Recovery r = restart();
    r.recover("shop");
    assertThat(f.fake.calls).hasSize(calls + 1);
    r.recover("shop");
    restart().recover("shop");
    assertThat(f.fake.calls).hasSize(calls + 1);
  }

  @Test
  @DisplayName("SYNC-43 BR-05 the queue was running: the interrupted ticket goes on first, then the rest in the PMO's order")
  void theQueueGoesOn() throws Exception {
    String a = f.implementing("S-43A");
    String b = f.tasks.create("shop", "FEAT", "S-43B", "B", "b", false, AgentServiceTest.MANUAL).task().id();
    String c = f.tasks.create("shop", "FEAT", "S-43C", "C", "c", false, AgentServiceTest.MANUAL).task().id();
    ready(b, "payment-service");
    ready(c, "notification-service");
    f.tasks.reorderQueue("shop", List.of(c, b));
    Files.createDirectories(runtime().getParent());
    Files.writeString(runtime(), "{\"queue\":{\"on\":true,\"auto\":false,\"current\":\"" + a + "\",\"skipped\":[]}}");

    f.fake.scripts.add(call -> {
      assertThat(call.prompt()).contains("DevMap khởi động lại khi phiên trước đang chạy").contains(a);
      assertThat(f.tasks.queue("shop")).extracting(t -> t.id()).containsExactly(c, b);
      return "ok";
    });
    restart().recover("shop");
    assertThat(f.fake.calls).extracting(x -> List.of(a, b, c).stream().filter(x.prompt()::contains).findFirst().orElse(""))
        .containsExactly(a, c, b);
    assertThat(runtime()).doesNotExist(); // the run is over: nothing left to go on with
  }

  @Test
  @DisplayName("BR-05 stopped while a retry was scheduled: it is on disk with its time and runs once after the start")
  void aRetryGoesOn() throws Exception {
    String id = f.implementing("S-05");
    f.config(f.projects.get("shop").config().room().withSelfFix(3, List.of(300)));
    f.fake.failures = 1;
    f.fake.failure = "mạng rớt";
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    String at = f.views.get("shop", id).waitingUntil();
    int calls = f.fake.calls.size();
    assertThat(Files.readString(runtime())).contains(id, "\"retry\"");
    restart().recover("shop");
    assertThat(f.views.get("shop", id).waitingUntil()).isNotNull().isEqualTo(at);
    assertThat(f.fake.calls).hasSize(calls);
    Files.writeString(runtime(), Files.readString(runtime()).replaceAll("\"at\" : \\d+", "\"at\" : 1000"));
    restart().recover("shop");
    restart().recover("shop");
    assertThat(f.fake.calls).hasSize(calls + 1);
  }

  @Test
  @DisplayName("SYNC-44 stopped in the middle of a finish: closed on start, nothing left (INV-1), the reason kept")
  void aCutFinishIsCompleted() throws Exception {
    String id = f.implementing("S-44");
    f.tasks.ask("shop", id, Actor.DEV, null, List.of("Câu 1?"));
    Files.createDirectories(runtime().getParent());
    Files.writeString(runtime(), "{\"closing\":[{\"ticket\":\"" + id + "\",\"to\":\"done\",\"reason\":\"đã push tay\"}]}");
    Recovery r = restart();
    assertThat(r.recover("shop")).isEmpty();
    assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
    assertThat(f.tasks.questions("shop", id)).isEmpty();
    assertThat(f.history(id)).contains("đã push tay", "đóng nốt");
    assertThat(runtime()).doesNotExist();

    // closed, but the tidying was cut or an older DevMap did not do it
    String old = f.implementing("S-44B");
    f.tasks.ask("shop", old, Actor.DEV, null, List.of("Câu 1?"));
    f.put(old, "done");
    assertThat(r.recover("shop")).isEmpty();
    assertThat(f.tasks.allQuestions("shop", old)).noneMatch(q -> q.open());
    String history = f.history(old);
    assertThat(r.recover("shop")).isEmpty();
    assertThat(f.history(old)).isEqualTo(history);
  }

  @Test
  @DisplayName("BR-11 stopped in the middle of a pause or a manual move: finished on start, schedules gone, once")
  void aCutPauseOrMoveIsCompleted() throws Exception {
    String paused = f.implementing("S-P");
    String moved = f.tasks.create("shop", "FEAT", "S-M", "Đổi tay", "Đổi tay").task().id();
    ready(moved, "payment-service");
    f.tasks.ask("shop", moved, Actor.DEV, null, List.of("Câu 1?"));
    Files.createDirectories(runtime().getParent());
    Files.writeString(runtime(), "{\"waits\":[{\"token\":\"t\",\"ticket\":\"" + moved + "\",\"role\":\"DEV\",\"kind\":\"quota\",\"at\":"
        + "9999999999,\"mode\":\"ASK\",\"question\":\"x\"}],\"closing\":[{\"ticket\":\"" + paused + "\",\"to\":\"paused\"},{\"ticket\":\""
        + moved + "\",\"to\":\"analysis\",\"reason\":\"làm lại\",\"keep_questions\":false}]}");
    Recovery r = restart();
    assertThat(r.recover("shop")).isEmpty();
    assertThat(f.status(paused)).isEqualTo(TaskStatus.PAUSED);
    assertThat(f.tasks.detail("shop", paused).task().previousStatus()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(f.status(moved)).isEqualTo(TaskStatus.ANALYSIS);
    assertThat(f.tasks.questions("shop", moved)).isEmpty();
    assertThat(f.agents.waitingQuota("shop", moved)).isFalse();
    assertThat(f.history(moved)).contains("làm nốt", "làm lại");
    assertThat(runtime()).doesNotExist();
    String history = f.history(moved);
    assertThat(r.recover("shop")).isEmpty();
    assertThat(f.history(moved)).isEqualTo(history);
  }

  @Test
  @DisplayName("BR-11 while a pause or a manual move runs it is on disk, afterwards not")
  void aMoveUnderWayIsOnDisk() throws Exception {
    String id = f.implementing("S-D");
    List<String> seen = new java.util.ArrayList<>();
    f.fake.scripts.add(c -> {
      Thread t = new Thread(() -> f.agents.pause("shop", id));
      t.start();
      for (int i = 0; i < 100 && seen.isEmpty(); i++) {
        try {
          Thread.sleep(50);
          String now = Files.exists(runtime()) ? Files.readString(runtime()) : "";
          if (now.contains("\"paused\"")) {
            seen.add(now);
          }
        } catch (Exception e) {
          throw new IllegalStateException(e);
        }
      }
      return "xong";
    });
    f.agents.ask("shop", id, "dev", "Làm tiếp", false);
    for (int i = 0; i < 200 && f.status(id) != TaskStatus.PAUSED; i++) {
      Thread.sleep(50);
    }
    assertThat(f.status(id)).isEqualTo(TaskStatus.PAUSED);
    assertThat(seen).hasSize(1);
    for (int i = 0; i < 100 && Files.exists(runtime()); i++) {
      Thread.sleep(50);
    }
    assertThat(runtime()).doesNotExist();
  }

  @Test
  @DisplayName("INV-8 a channel that still reads an old summary is found")
  void anOldSummaryIsFound() {
    String id = f.implementing("S-I8");
    assertThat(f.views.violations("shop")).isEmpty();
    f.put(id, "cancelled"); // changed behind DevMap's back: nothing told the summary
    assertThat(f.views.violations("shop")).anyMatch(v -> v.startsWith("INV-8 " + id));
    assertThat(f.views.violations("shop")).noneMatch(v -> v.startsWith("INV-8")); // looked at again: right
  }

  @Test
  @DisplayName("SYNC-46 machine A closed the ticket and B pulled it: B drops its schedule and shows nothing for the PMO")
  void closedOnAnotherMachine() {
    String id = f.implementing("S-46");
    f.fake.failures = 1;
    f.fake.failure = "Claude AI usage limit reached|9999999999";
    f.agents.answer("shop", id, "dev", "Làm tiếp", false, true);
    assertThat(f.agents.waitingQuota("shop", id)).isTrue();
    f.views.list("shop");
    f.put(id, "done"); // what the pull brought
    Status s = new Status("shop", State.SYNCED, "may-b", null, null, true, false, false, null, 0, 0, false, "x", null, List.of(), List.of(),
        null);
    new Recovery(f.projects, f.tasks, f.agents, f.sync, f.views, f.otherMachine).onSync(new SyncChanged(s, true));
    f.views.onSync(new SyncChanged(s, true));
    assertThat(f.agents.waitingQuota("shop", id)).isFalse();
    assertThat(f.views.get("shop", id).pmoItems()).isEmpty();
    assertThat(f.views.violations("shop")).isEmpty();
  }

  @Test
  @DisplayName("BR-06 the CLI and a project another machine holds are left alone")
  void readOnlyProjectsAreLeftAlone() throws Exception {
    String id = f.implementing("S-RO");
    Files.createDirectories(runtime().getParent());
    Files.writeString(runtime(), "{\"closing\":[{\"ticket\":\"" + id + "\",\"to\":\"done\",\"reason\":\"x\"}]}");
    f.lockedBy = "may-a";
    Recovery r = restart();
    r.check();
    assertThat(f.status(id)).isEqualTo(TaskStatus.IMPLEMENT);
    f.lockedBy = null; // this machine took over
    r.check();
    assertThat(f.status(id)).isEqualTo(TaskStatus.DONE);
  }
}
