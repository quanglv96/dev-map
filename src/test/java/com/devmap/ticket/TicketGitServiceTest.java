package com.devmap.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.devmap.SampleRepos;
import com.devmap.config.ProjectRepository;
import com.devmap.config.ProjectService;
import com.devmap.config.ProjectService.RepoInput;
import com.devmap.config.ServiceDetector;
import com.devmap.config.WorkspaceRepository;
import com.devmap.git.GitService;
import com.devmap.rule.QualityGate;
import com.devmap.rule.RuleRepository;
import com.devmap.rule.RuleService;
import com.devmap.rule.Rules;
import com.devmap.secret.SecretMasker;
import com.devmap.ticket.TaskService.Actor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TicketGitServiceTest {

  @TempDir
  Path tmp;

  final GitService git = new GitService();
  final List<Object> events = new ArrayList<>();
  Path repos;
  TaskService tasks;
  RuleService rules;
  TicketGitService dev;
  ProjectService projects;

  @BeforeEach
  void setUp() throws Exception {
    repos = SampleRepos.create(tmp.resolve("repos"));
    for (String svc : List.of("order-service", "payment-service")) {
      Path r = repos.resolve(svc);
      git.run(r, "config", "user.name", "devmap-test");
      git.run(r, "config", "user.email", "devmap@example.invalid");
      Path bare = tmp.resolve("origin").resolve(svc + ".git");
      assertThat(git.run(tmp, "clone", "-q", "--bare", r.toString(), bare.toString()).ok()).isTrue();
      git.run(r, "remote", "add", "origin", bare.toString());
      git.run(r, "fetch", "-q", "origin");
    }
    projects = new ProjectService(new WorkspaceRepository(tmp.resolve("home")), new ProjectRepository(),
        new ServiceDetector(), git);
    projects.create("shop", tmp.resolve("data"), "#ff8800", List.of(
        new RepoInput(repos.resolve("order-service").toString(), "test"),
        new RepoInput(repos.resolve("payment-service").toString(), "main")));
    TaskRepository taskRepo = new TaskRepository();
    tasks = new TaskService(projects, taskRepo, new SecretMasker(), new RequestCleaner(), events::add, git);
    rules = new RuleService(projects, new RuleRepository(), new QualityGate());
    Rules def = rules.projectDefault("shop");
    // cheap commands instead of mvn: the gate mechanics are what is under test here
    rules.saveDefault("shop", new Rules("maven", def.git(), new Rules.Quality(true, true, List.of("git status"), true, "java -version",
        false, "", 2), def.scope()));
    dev = new TicketGitService(tasks, taskRepo, git, rules, events::add);
  }

  private String readyTicket() {
    String id = tasks.create("shop", "FEAT", "NYX-7", "Hoàn tiền", "Thêm hoàn tiền ở order-service, gọi payment-service").task().id();
    tasks.transition("shop", id, "analysis", Actor.SA);
    tasks.transition("shop", id, "wait_approval", Actor.SA);
    tasks.writeDoc("shop", id, "plan.md", "# Plan", Actor.PMO);
    tasks.transition("shop", id, "ready", Actor.PMO);
    return id;
  }

  /**
   * FR-24/26/27, NFR-07, AC-05, AC-10: ticket branch per repo from the newest base branch, Dev never commits, scope needs the PMO,
   * the layering violation fails the gate, SA only after a passing gate on the code as it is, and the PMO's push confirmation makes
   * the ticket's one commit and pushes it.
   */
  @Test
  void ticketFromWorktreeToConfirmedPush() throws Exception {
    // someone pushed to the base branch after DevMap last fetched: start must pull it
    SampleRepos.commit(repos.resolve("order-service"), "test", Map.of("NEWS.md", "new on test\n"));
    git.run(repos.resolve("order-service"), "push", "-q", "origin", "test");
    String id = readyTicket();

    TicketGitService.View v = dev.start("shop", id, Actor.DEV);
    assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.IMPLEMENT);
    assertThat(v.repos()).extracting(TicketGitService.RepoView::repo).containsExactlyInAnyOrder("order-service", "payment-service");
    Path order = Path.of(v.repos().stream().filter(r -> r.repo().equals("order-service")).findFirst().orElseThrow().worktree());
    assertThat(order).isEqualTo(repos.resolve("order-service")); // edited in the service repo itself, no worktree copy
    assertThat(order.resolve("NEWS.md")).exists();
    assertThat(git.run(order, "branch", "--show-current").output()).isEqualTo("feature/NYX-7-hoan-tien");
    assertThat(events).contains(new TicketGitService.BasePulled("shop"));

    // FR-32: a dependency file needs the PMO; FR-34: a secret file is never committed
    Files.writeString(order.resolve("src/main/java/com/shop/order/service/RefundService.java"),
        "package com.shop.order.service;\n\npublic class RefundService {\n}\n");
    Path pom = order.resolve("pom.xml");
    Files.writeString(pom, Files.readString(pom).replace("</project>", "<!-- dep -->\n</project>"));
    TicketGitService.ScopeCheck sc = dev.checkScope("shop", id, "order-service");
    assertThat(sc.needApproval()).containsExactly("pom.xml");
    assertThatThrownBy(() -> dev.commit("shop", id, "order-service", "add refund", Actor.DEV)).isInstanceOf(PmoOnlyException.class);
    assertThatThrownBy(() -> dev.approve("shop", id, "order-service", List.of("pom.xml"), Actor.DEV)).isInstanceOf(PmoOnlyException.class);
    Files.writeString(order.resolve(".env"), "X=1\n");
    dev.approve("shop", id, "order-service", List.of("pom.xml"), Actor.PMO);
    assertThatThrownBy(() -> dev.commit("shop", id, "order-service", "add refund", Actor.PMO)).hasMessageContaining(".env");
    git.run(order, "checkout", "--", ".env");
    String base = git.head(order);

    // AIR-13 / AC-10: SA only after a passing gate; a change that adds a Controller → Repository shortcut fails it
    assertThatThrownBy(() -> tasks.transition("shop", id, "verify", Actor.DEV)).hasMessageContaining("quality gate");
    Path refund = order.resolve("src/main/java/com/shop/order/web/RefundController.java");
    Files.writeString(refund, "package com.shop.order.web;\n\nimport com.shop.order.repository.OrderRepository;\n\n"
        + "@org.springframework.web.bind.annotation.RestController\npublic class RefundController {\n"
        + "  private final OrderRepository orders = null;\n}\n");
    List<QualityGate.Result> results = dev.gate("shop", id, Actor.DEV);
    assertThat(results).filteredOn(r -> r.service().equals("order-service")).singleElement()
        .satisfies(r -> assertThat(r.passed()).isFalse());
    assertThat(tasks.readDoc("shop", id, "tests.md").content()).contains("RefundController → OrderRepository", "KHÔNG ĐẠT");
    Files.delete(refund);
    // the violation already on the base branch (OrderReportController) is listed but does not block this ticket
    assertThat(dev.gate("shop", id, Actor.DEV)).allMatch(QualityGate.Result::passed);
    assertThat(tasks.readDoc("shop", id, "tests.md").content()).contains("Vi phạm có sẵn", "OrderReportController", "ĐẠT");
    assertThat(git.head(order)).isEqualTo(base); // gate passed on uncommitted code: nothing committed yet
    // an edit after the gate is not the code that passed: SA waits until the gate runs again on it
    Path stray = order.resolve("stray.txt");
    Files.writeString(stray, "x");
    assertThatThrownBy(() -> tasks.transition("shop", id, "verify", Actor.DEV)).hasMessageContaining("quality gate");
    Files.delete(stray);
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);

    String changes = tasks.readDoc("shop", id, "changes.md").content();
    assertThat(changes).contains("feature/NYX-7-hoan-tien", "RefundService.java", "Push: chưa", "Chưa commit");

    // AC-05: no push without the PMO, Done only through the confirmed push
    Path origin = tmp.resolve("origin/order-service.git");
    assertThatThrownBy(() -> tasks.transition("shop", id, "done", Actor.PMO)).hasMessageContaining("Chưa push");
    assertThatThrownBy(() -> dev.confirmPush("shop", id, Actor.DEV)).isInstanceOf(PmoOnlyException.class);
    assertThat(git.run(origin, "rev-parse", "--verify", "--quiet", "refs/heads/feature/NYX-7-hoan-tien").ok()).isFalse();
    dev.confirmPush("shop", id, Actor.PMO);
    assertThat(git.run(origin, "rev-parse", "refs/heads/feature/NYX-7-hoan-tien").output()).isEqualTo(git.head(order));
    assertThat(git.log(order, base, git.head(order))).singleElement().asString().endsWith("NYX-7: Hoàn tiền"); // the one commit
    assertThat(git.show(order, "HEAD", "pom.xml")).contains("<!-- dep -->");
    assertThat(git.uncommitted(order)).isEmpty();
    assertThat(git.run(tmp.resolve("origin/payment-service.git"), "branch", "--list", "feature/*").output()).isEmpty();
    assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.DONE);
    assertThat(tasks.readDoc("shop", id, "history.md").content()).contains("PMO xác nhận push");
  }

  /**
   * room.push_tests false: the remote gets the verified code without the ticket's test files, in commits that never held them;
   * the local branch keeps the tests, and a second round pushes fast-forward on top of the first.
   */
  @Test
  void pushWithoutTestsKeepsTestFilesLocal() throws Exception {
    projects.update("shop", projects.get("shop").config().withRoom(com.devmap.config.RoomConfig.DEFAULT.withPushTests(false)));
    String id = readyTicket();
    Path order = Path.of(dev.start("shop", id, Actor.DEV).repos().stream().filter(r -> r.repo().equals("order-service")).findFirst()
        .orElseThrow().worktree());
    String base = git.head(order);
    String code = "src/main/java/com/shop/order/service/RefundService.java";
    String test = "src/test/java/com/shop/order/service/RefundServiceTest.java";
    Files.writeString(order.resolve(code), "package com.shop.order.service;\n\npublic class RefundService {\n}\n");
    Files.createDirectories(order.resolve(test).getParent());
    Files.writeString(order.resolve(test), "package com.shop.order.service;\n\nclass RefundServiceTest {\n}\n");
    assertThat(dev.gate("shop", id, Actor.DEV)).allMatch(QualityGate.Result::passed);
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);
    dev.confirmPush("shop", id, Actor.PMO);

    Path origin = tmp.resolve("origin/order-service.git");
    String branch = "refs/heads/feature/NYX-7-hoan-tien";
    String pushed = git.run(origin, "rev-parse", branch).output();
    assertThat(pushed).isNotEqualTo(git.head(order));
    assertThat(git.show(origin, pushed, code)).contains("class RefundService");
    assertThat(git.show(origin, pushed, test)).isNull();
    assertThat(git.run(origin, "rev-list", base + ".." + pushed).output().lines()).hasSize(1);
    assertThat(order.resolve(test)).exists();
    assertThat(git.show(order, git.head(order), test)).isNotNull();
    assertThat(tasks.readDoc("shop", id, "history.md").content()).contains("không kèm test");
    assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.DONE);

    // next push builds on the previous test-free commit, so the remote fast-forwards
    String second = git.commitWithout(order, git.head(order), base,
        List.of(git.run(order, "rev-parse", "refs/devmap/pushed/feature/NYX-7-hoan-tien").output().strip()),
        TicketGitService::isTestFile, "again");
    assertThat(git.run(order, "merge-base", "--is-ancestor", pushed, second).ok()).isTrue();
  }

  /** FR-30: a ticket branch matching a protected pattern can neither be worked on nor pushed; there is no force flag. */
  /** D-65: only the PMO, only with a reason; the waived code (uncommitted) then pushes like a passed one. */
  /** Start checks out the main branch and pulls it, then branches off under the short English name SA gave. */
  @Test
  void startPullsTheMainBranchThenUsesTheEnglishBranchName() throws Exception {
    Path order = repos.resolve("order-service");
    SampleRepos.commit(order, "test", Map.of("NEWS.md", "new on test\n"));
    git.run(order, "push", "-q", "origin", "test");
    git.run(order, "branch", "-f", "test", "test~1"); // local main branch is behind origin
    String id = readyTicket();
    assertThat(tasks.setBranch("shop", id, "Refund on cancelled order now", Actor.SA).branch())
        .isEqualTo("feature/NYX-7-refund-on-cancelled-order");

    dev.start("shop", id, Actor.DEV);
    assertThat(git.run(order, "branch", "--show-current").output()).isEqualTo("feature/NYX-7-refund-on-cancelled-order");
    assertThat(git.run(order, "rev-parse", "test").output()).isEqualTo(git.run(order, "rev-parse", "origin/test").output());
    assertThat(order.resolve("NEWS.md")).exists();
    assertThatThrownBy(() -> tasks.setBranch("shop", id, "other name", Actor.SA)).hasMessageContaining("không đổi tên");
  }

  @Test
  void pmoWaivesGateWithReason() throws Exception {
    String id = readyTicket();
    TicketGitService.View v = dev.start("shop", id, Actor.DEV);
    Path order = Path.of(v.repos().stream().filter(r -> r.repo().equals("order-service")).findFirst().orElseThrow().worktree());
    Files.writeString(order.resolve("stray.txt"), "x");

    assertThatThrownBy(() -> dev.waiveGate("shop", id, "env", "build cần token", Actor.DEV)).isInstanceOf(PmoOnlyException.class);
    assertThatThrownBy(() -> dev.waiveGate("shop", id, "other", " ", Actor.PMO)).hasMessageContaining("cần ghi rõ");

    dev.waiveGate("shop", id, "env", "build cần token GitHub, PMO build tay đạt", Actor.PMO);
    assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.VERIFY);
    assertThat(tasks.readDoc("shop", id, "tests.md").content()).contains("PMO bỏ qua gate", "PMO build tay đạt");
    assertThat(tasks.readDoc("shop", id, "history.md").content()).contains("PMO bỏ qua quality gate");
    assertThatThrownBy(() -> dev.waiveGate("shop", id, "env", "lần nữa", Actor.PMO)).hasMessageContaining("Dev triển khai");
    assertThat(dev.view("shop", id).repos()).filteredOn(r -> r.repo().equals("order-service")).singleElement()
        .satisfies(r -> assertThat(r.gatePassed()).isTrue());
  }

  /** D-65: a pre-existing error the PMO waived does not fail later gates of the ticket; a new error still does. */
  @Test
  void waivedErrorStaysWaivedButNewErrorFails() throws Exception {
    // about compile errors only: the clean gate waits for the tests, so its own findings would be new ones the PMO never waived
    projects.update("shop", projects.get("shop").config().withCleanCode(com.devmap.config.CleanCodeConfig.OFF));
    Rules def = rules.projectDefault("shop");
    rules.saveDefault("shop", new Rules("maven", def.git(), new Rules.Quality(true, true, List.of("git status"), true,
        "java Broken.java", false, "", 2), def.scope()));
    String id = readyTicket();
    TicketGitService.View v = dev.start("shop", id, Actor.DEV);
    Path order = Path.of(v.repos().stream().filter(r -> r.repo().equals("order-service")).findFirst().orElseThrow().worktree());
    Files.writeString(order.resolve("Broken.java"), "class Broken { void a() { missingOne(); } }\n");

    assertThat(dev.gate("shop", id, Actor.DEV)).anyMatch(r -> !r.passed());
    dev.waiveGate("shop", id, "known_failures", "WithdrawBearServiceTest lỗi sẵn ở nhánh test", Actor.PMO);
    tasks.forceStatus("shop", id, "implement", "SA trả lại", Actor.PMO);

    Files.writeString(order.resolve("Broken.java"), "class Broken {\n  void a() { missingOne(); }\n}\n"); // same error, other line
    dev.gate("shop", id, Actor.DEV);
    assertThat(dev.view("shop", id).repos()).filteredOn(r -> r.repo().equals("order-service")).singleElement()
        .satisfies(r -> assertThat(r.gatePassed()).isTrue());
    assertThat(tasks.readDoc("shop", id, "tests.md").content()).contains("chỉ lỗi PMO đã bỏ qua");

    Files.writeString(order.resolve("Broken.java"), "class Broken { void a() { missingOne(); missingTwo(); } }\n");
    dev.gate("shop", id, Actor.DEV);
    assertThat(dev.view("shop", id).repos()).filteredOn(r -> r.repo().equals("order-service")).singleElement()
        .satisfies(r -> assertThat(r.gatePassed()).isFalse());
  }

  @Test
  void protectedBranchesAreRefused() {
    Rules def = rules.projectDefault("shop");
    rules.saveDefault("shop", new Rules("maven", new Rules.Git("{code}: {message}", List.of("feature/*")), def.quality(), def.scope()));
    String id = readyTicket();
    assertThatThrownBy(() -> dev.start("shop", id, Actor.PMO)).hasMessageContaining("bảo vệ");
    assertThatThrownBy(() -> git.push(repos.resolve("order-service"), "0".repeat(40), "+main")).hasMessageContaining("không hợp lệ");
  }

  /** Code changed after the gate passed (e.g. a commit by hand in the repo) is not pushed until it passes again. */
  @Test
  void pushOnlyTheVerifiedCommit() throws Exception {
    String id = readyTicket();
    tasks.setRepos("shop", id, List.of("payment-service"), Actor.PMO);
    Path wt = Path.of(dev.start("shop", id, Actor.PMO).repos().get(0).worktree());
    Files.writeString(wt.resolve("CHANGELOG.md"), "refund\n");
    dev.gate("shop", id, Actor.PMO);
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);
    Files.writeString(wt.resolve("CHANGELOG.md"), "refund v2\n");
    git.commitAll(wt, "NYX-7: sneaky");
    assertThatThrownBy(() -> dev.confirmPush("shop", id, Actor.PMO)).hasMessageContaining("chưa qua quality gate");
  }

  /** PMO option: no ticket branch, no checkout: code on the branch the repo is on (here main); the one commit is pushed there. */
  @Test
  void directModePushesToTheBaseBranch() throws Exception {
    String id = readyTicket();
    tasks.setRepos("shop", id, List.of("payment-service"), Actor.PMO);
    assertThatThrownBy(() -> dev.setDirect("shop", id, true, Actor.DEV)).isInstanceOf(PmoOnlyException.class);
    dev.setDirect("shop", id, true, Actor.PMO);
    TicketGitService.RepoView r = dev.start("shop", id, Actor.PMO).repos().get(0);
    assertThat(r.branch()).isEqualTo("main");
    Path wt = Path.of(r.worktree());
    assertThat(wt).isEqualTo(repos.resolve("payment-service"));
    assertThat(git.run(wt, "branch", "--show-current").output()).isEqualTo("main"); // edited right on the base branch
    assertThatThrownBy(() -> dev.setDirect("shop", id, false, Actor.PMO)).hasMessageContaining("worktree");
    String before = git.head(wt);
    Files.writeString(wt.resolve("CHANGELOG.md"), "refund\n");
    dev.gate("shop", id, Actor.PMO);
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);
    dev.confirmPush("shop", id, Actor.PMO);
    assertThat(git.log(wt, before, git.head(wt))).singleElement().asString().endsWith("NYX-7: Hoàn tiền");
    Path origin = tmp.resolve("origin/payment-service.git");
    assertThat(git.run(origin, "rev-parse", "refs/heads/main").output()).isEqualTo(git.head(wt));
    assertThat(git.run(origin, "branch", "--list", "feature/*").output()).isEmpty();
    assertThat(git.run(repos.resolve("payment-service"), "branch", "--show-current").output()).isEqualTo("main");
  }

  /**
   * Direct mode on a branch that is not the base: DevMap does not check anything out, codes on that branch, keeps the code
   * uncommitted across a second pull of the base (next Dev session), and pushes the one commit to that branch.
   */
  @Test
  void directModeCodesOnTheCheckedOutBranch() throws Exception {
    String id = readyTicket();
    tasks.setRepos("shop", id, List.of("payment-service"), Actor.PMO);
    dev.setDirect("shop", id, true, Actor.PMO);
    Path wt = repos.resolve("payment-service");
    git.run(wt, "checkout", "-q", "-b", "hotfix/local");
    TicketGitService.RepoView r = dev.start("shop", id, Actor.PMO).repos().get(0);
    assertThat(r.branch()).isEqualTo("hotfix/local");
    assertThat(git.currentBranch(wt)).isEqualTo("hotfix/local");
    String before = git.head(wt);
    Files.writeString(wt.resolve("CHANGELOG.md"), "refund\n");
    Path side = tmp.resolve("teammate"); // a teammate pushes to main meanwhile; the repo itself stays on hotfix/local
    git.run(wt, "worktree", "add", "-q", side.toString(), "main");
    Files.writeString(side.resolve("OTHER.md"), "from a teammate\n");
    git.run(side, "add", "OTHER.md");
    git.run(side, "commit", "-q", "-m", "teammate");
    git.run(side, "push", "-q", "origin", "main");
    git.run(wt, "worktree", "remove", side.toString());
    dev.start("shop", id, Actor.DEV); // next Dev session: base pulled in, own uncommitted code kept
    assertThat(git.currentBranch(wt)).isEqualTo("hotfix/local");
    assertThat(wt.resolve("OTHER.md")).exists();
    assertThat(git.uncommitted(wt)).containsExactly("CHANGELOG.md");
    assertThat(git.run(wt, "stash", "list").output()).isEmpty();
    dev.gate("shop", id, Actor.PMO);
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);
    dev.confirmPush("shop", id, Actor.PMO);
    assertThat(git.log(wt, before, git.head(wt))).hasSize(2).first().asString().endsWith("NYX-7: Hoàn tiền"); // + the teammate's
    assertThat(git.run(tmp.resolve("origin/payment-service.git"), "rev-parse", "refs/heads/hotfix/local").output())
        .isEqualTo(git.head(wt));
  }

  /**
   * dev.json came from another machine and the reopened ticket touches one repo: the gate runs only on that repo, the other's path
   * means this machine's copy (no "nhánh null"), and new commits on the other's base branch do not block the push.
   */
  @Test
  void reopenedTicketWithARepoPathFromAnotherMachine() throws Exception {
    String id = readyTicket();
    dev.setDirect("shop", id, true, Actor.PMO);
    dev.start("shop", id, Actor.PMO);
    Path payment = repos.resolve("payment-service");
    Path order = repos.resolve("order-service");
    Path folder = tasks.stored("shop", id).folder();
    TaskRepository taskRepo = new TaskRepository();
    DevState state = taskRepo.readDevState(folder);
    DevState.RepoWork other = state.repo("payment-service");
    String pushed = git.head(payment);
    taskRepo.writeDevState(folder, state.with(new DevState.RepoWork(other.repo(), "Z:/other-machine/payment-service", other.branch(),
        other.baseBranch(), other.baseCommit(), git.tree(payment, pushed), pushed, other.pulledAt())));
    tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);

    assertThat(dev.view("shop", id).repos()).filteredOn(r -> r.repo().equals("payment-service")).singleElement()
        .satisfies(r -> {
          assertThat(Path.of(r.worktree())).isEqualTo(payment);
          assertThat(r.head()).isEqualTo(pushed);
        });
    assertThat(dev.diff("shop", id, "payment-service")).isNotNull();

    Files.writeString(order.resolve("CHANGELOG.md"), "refund\n");
    assertThat(dev.gate("shop", id, Actor.DEV)).isNotEmpty().allMatch(r -> !r.service().equals("payment-service"));
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);
    SampleRepos.commit(payment, "main", Map.of("OTHER.md", "from a teammate\n"));
    dev.confirmPush("shop", id, Actor.PMO);
    assertThat(tasks.detail("shop", id).task().status()).isEqualTo(TaskStatus.DONE);
    assertThat(git.run(tmp.resolve("origin/payment-service.git"), "rev-parse", "refs/heads/main").output()).isEqualTo(pushed);
  }

  /** Done ticket reopened for extra logic: the old branch stays while unmerged, a merged one gives way to a fresh branch. */
  @Test
  void reopenAfterMergeCodesOnANewBranch() throws Exception {
    String id = readyTicket();
    tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    Path order = repos.resolve("order-service");
    dev.start("shop", id, Actor.DEV);
    Files.writeString(order.resolve("CHANGELOG.md"), "refund\n");
    dev.gate("shop", id, Actor.DEV);
    tasks.transition("shop", id, "verify", Actor.DEV);
    tasks.transition("shop", id, "wait_confirm", Actor.SA);
    dev.confirmPush("shop", id, Actor.PMO);
    String old = "feature/NYX-7-hoan-tien";
    Runnable again = () -> {
      tasks.reopen("shop", id, "logic", "Thêm lý do hoàn tiền", Actor.PMO);
      tasks.transition("shop", id, "wait_approval", Actor.SA);
      tasks.transition("shop", id, "implement", Actor.PMO);
      dev.start("shop", id, Actor.DEV);
    };

    // not merged yet: the extra code goes on the same branch
    again.run();
    assertThat(tasks.detail("shop", id).task().branch()).isEqualTo(old);
    assertThat(git.currentBranch(order)).isEqualTo(old);
    tasks.forceStatus("shop", id, "done", "test", Actor.PMO);

    // the team merged it into test: a new branch from the base, which already holds the merged code
    git.run(order, "push", "-q", "origin", old + ":test");
    again.run();
    assertThat(tasks.detail("shop", id).task().branch()).isEqualTo(old + "-r2");
    assertThat(git.currentBranch(order)).isEqualTo(old + "-r2");
    assertThat(order.resolve("CHANGELOG.md")).hasContent("refund\n");
    assertThat(tasks.readDoc("shop", id, "history.md").content()).contains("đã merge vào nhánh nền");
  }

  /** The repo's history was rewritten after start: the recorded base commit is gone, the view falls back to the base branch. */
  @Test
  void baseCommitGoneAfterHistoryRewrite() throws Exception {
    String id = readyTicket();
    dev.start("shop", id, Actor.PMO);
    Path folder = tasks.stored("shop", id).folder();
    TaskRepository taskRepo = new TaskRepository();
    DevState state = taskRepo.readDevState(folder);
    DevState.RepoWork w = state.repo("payment-service");
    String gone = "1a1cfcdf51f8bfd9c89b0400062e3d8a73a04ab1";
    taskRepo.writeDevState(folder, state.with(new DevState.RepoWork(w.repo(), w.worktree(), w.branch(), w.baseBranch(), gone,
        w.gateHead(), w.pushedHead(), w.pulledAt())));

    assertThat(dev.view("shop", id).repos()).filteredOn(r -> r.repo().equals("payment-service")).singleElement()
        .satisfies(r -> {
          assertThat(r.baseCommit()).isNotEqualTo(gone).isEqualTo(git.resolveBranch(Path.of(r.worktree()), r.baseBranch()));
          assertThat(r.commits()).isEmpty();
        });
    assertThat(dev.diff("shop", id, "payment-service")).isNotNull();
  }

  /** A ticket begun in an old detached worktree: pulling the base moves its uncommitted code into the service repo, losing none. */
  @Test
  void oldWorktreeChangesMoveIntoTheServiceRepo() throws Exception {
    String id = readyTicket();
    tasks.setRepos("shop", id, List.of("payment-service"), Actor.PMO);
    dev.setDirect("shop", id, true, Actor.PMO);
    Path main = repos.resolve("payment-service");
    dev.start("shop", id, Actor.PMO);
    Path old = tmp.resolve("wt/payment-service");
    assertThat(git.run(main, "worktree", "add", "-q", "--detach", old.toString(), "main").ok()).isTrue();
    Files.writeString(old.resolve("README.md"), "edited in the old worktree\n");
    Files.writeString(old.resolve("NEW.md"), "new file\n");
    TaskRepository taskRepo = new TaskRepository();
    Path folder = tasks.stored("shop", id).folder();
    DevState st = taskRepo.readDevState(folder);
    DevState.RepoWork w = st.repo("payment-service");
    taskRepo.writeDevState(folder, st.with(new DevState.RepoWork(w.repo(), old.toString().replace('\\', '/'), w.branch(),
        w.baseBranch(), w.baseCommit(), null, null, w.pulledAt())));
    assertThatThrownBy(() -> dev.commit("shop", id, "payment-service", "x", Actor.PMO)).hasMessageContaining("không có thay đổi");

    TicketGitService.RepoView r = dev.start("shop", id, Actor.PMO).repos().get(0);
    assertThat(Path.of(r.worktree())).isEqualTo(main);
    assertThat(old).doesNotExist();
    assertThat(r.uncommitted()).containsExactlyInAnyOrder("README.md", "NEW.md");
    assertThat(Files.readString(main.resolve("README.md"))).contains("edited in the old worktree");
    assertThat(git.run(main, "stash", "list").output()).isEmpty();
  }

  /** The gate scopes lint to the lines a ticket changed: committed edits, uncommitted edits, deletions, untracked files. */
  @Test
  void changedLinesSinceBase() throws Exception {
    Path r = repos.resolve("payment-service");
    String base = git.head(r);
    Files.writeString(r.resolve("legacy.txt"), "a\nb\nc\nd\ne\n");
    git.commitAll(r, "base");
    base = git.head(r);
    Files.writeString(r.resolve("legacy.txt"), "a\nB\nc\ne\n"); // line 2 edited, line 4 (d) deleted
    git.commitAll(r, "edit");
    Files.writeString(r.resolve("legacy.txt"), "a\nB\nc\ne\nf\n"); // uncommitted: line 5 added
    Files.writeString(r.resolve("new.txt"), "x\n");
    Map<String, Set<Integer>> lines = git.changedLines(r, base);
    assertThat(lines.get("legacy.txt")).contains(2, 3, 4, 5).doesNotContain(1);
    assertThat(lines.get("new.txt")).isEmpty();
  }

  /** AC-18 / FR-55: unfinished work on A is WIP-committed and pushed only after the PMO confirms; B continues on that commit. */
  @Test
  void handoffPushesWipAndOtherMachineContinuesOnTheSameCommit() throws Exception {
    String id = readyTicket();
    dev.start("shop", id, Actor.DEV);
    Path order = repos.resolve("order-service");
    Path bare = tmp.resolve("origin/order-service.git");
    Files.writeString(order.resolve("WIP.md"), "dở dang\n");
    assertThat(dev.handoffPlan("shop", id)).filteredOn(r -> r.repo().equals("order-service"))
        .singleElement().satisfies(r -> assertThat(r.uncommitted()).containsExactly("WIP.md"));

    assertThatThrownBy(() -> dev.handoff("shop", id, "may-a", Actor.DEV)).isInstanceOf(PmoOnlyException.class);
    assertThat(git.run(bare, "branch", "--list", "feature/NYX-7-hoan-tien").output()).as("nothing pushed without the PMO").isEmpty();

    List<Task.Handoff.Repo> pushed = dev.handoff("shop", id, "may-a", Actor.PMO);
    Task.Handoff.Repo o = pushed.stream().filter(r -> r.repo().equals("order-service")).findFirst().orElseThrow();
    assertThat(git.run(order, "log", "-1", "--format=%s").output()).isEqualTo("NYX-7: WIP: hand off to another machine");
    assertThat(git.run(bare, "rev-parse", "feature/NYX-7-hoan-tien").output()).isEqualTo(o.commit());
    assertThat(tasks.detail("shop", id).task().handoff().machine()).isEqualTo("may-a");

    // machine B: its own clones of the service repos and its own ~/.devmap, the same (synced) data folder
    ProjectService projectsB = new ProjectService(new WorkspaceRepository(tmp.resolve("homeB")), new ProjectRepository(),
        new ServiceDetector(), git);
    projectsB.create("shop", tmp.resolve("data"), null, List.of());
    for (String svc : List.of("order-service", "payment-service")) {
      Path clone = tmp.resolve("machineB").resolve(svc);
      assertThat(git.run(tmp, "clone", "-q", tmp.resolve("origin").resolve(svc + ".git").toString(), clone.toString()).ok()).isTrue();
      git.run(clone, "config", "user.name", "devmap-test");
      git.run(clone, "config", "user.email", "devmap@example.invalid");
      projectsB.locateRepo("shop", svc, clone.toString());
    }
    TaskService tasksB = new TaskService(projectsB, new TaskRepository(), new SecretMasker(), new RequestCleaner(), e -> { }, git);
    TicketGitService devB = new TicketGitService(tasksB, new TaskRepository(), git,
        new RuleService(projectsB, new RuleRepository(), new QualityGate()), e -> { });

    TicketGitService.View v = devB.resume("shop", id, "may-b", Actor.PMO);
    Path orderB = tmp.resolve("machineB/order-service");
    assertThat(git.run(orderB, "branch", "--show-current").output()).isEqualTo("feature/NYX-7-hoan-tien");
    assertThat(git.head(orderB).strip()).isEqualTo(o.commit());
    assertThat(orderB.resolve("WIP.md")).hasContent("dở dang");
    assertThat(v.repos()).filteredOn(r -> r.repo().equals("order-service")).singleElement()
        .satisfies(r -> assertThat(Path.of(r.worktree())).isEqualTo(orderB));
    assertThat(tasksB.detail("shop", id).task().handoff()).isNull();
  }

  /** The Jira key arrives after the branch exists: renamed with the uncommitted code; a pushed branch stays and a new one is used. */
  @Test
  void branchTakesTheJiraKeyAfterItWasCreated() throws Exception {
    String id = readyTicket();
    dev.start("shop", id, Actor.PMO);
    Path order = repos.resolve("order-service");
    Path payment = repos.resolve("payment-service");
    Files.writeString(order.resolve("wip.txt"), "wip\n");
    git.run(payment, "push", "-q", "origin", "feature/NYX-7-hoan-tien");
    git.run(payment, "fetch", "-q", "origin");

    tasks.setExternalRef("shop", id, "LB-12", true, Actor.DEVMAP);
    assertThat(events).contains(new TaskService.JiraKeyed("shop", id, "LB-12"));
    dev.useJiraKey("shop", id, "LB-12");

    String to = "feature/LB-12-hoan-tien";
    assertThat(tasks.detail("shop", id).task().branch()).isEqualTo(to);
    assertThat(dev.view("shop", id).repos()).extracting(TicketGitService.RepoView::branch).containsOnly(to);
    assertThat(git.currentBranch(order)).isEqualTo(to);
    assertThat(git.currentBranch(payment)).isEqualTo(to);
    assertThat(order.resolve("wip.txt")).exists();
    assertThat(git.branchExists(order, "feature/NYX-7-hoan-tien")).isFalse();
    assertThat(git.branchExists(payment, "feature/NYX-7-hoan-tien")).isTrue();
    // a second call changes nothing
    dev.useJiraKey("shop", id, "LB-12");
    assertThat(tasks.detail("shop", id).task().branch()).isEqualTo(to);
  }

  /** A branch with the Jira name already there: nothing changes in any repo. */
  @Test
  void jiraBranchAlreadyThereChangesNothing() throws Exception {
    String id = readyTicket();
    dev.start("shop", id, Actor.PMO);
    git.run(repos.resolve("payment-service"), "branch", "feature/LB-12-hoan-tien");
    assertThatThrownBy(() -> dev.useJiraKey("shop", id, "LB-12")).hasMessageContaining("đã có branch");
    assertThat(git.currentBranch(repos.resolve("order-service"))).isEqualTo("feature/NYX-7-hoan-tien");
    assertThat(tasks.detail("shop", id).task().branch()).isEqualTo("feature/NYX-7-hoan-tien");
  }

  /** D-133: a reopened ticket got a new repo while the pushed commit of the first one was amended by hand: the new repo opens anyway. */
  @Test
  void aRepoThatCannotBePulledDoesNotKeepTheOthersClosed() throws Exception {
    String id = readyTicket();
    dev.setDirect("shop", id, true, Actor.PMO);
    Path order = repos.resolve("order-service");
    Path payment = repos.resolve("payment-service");
    git.run(order, "checkout", "-q", "test");
    git.run(payment, "checkout", "-q", "main");
    tasks.setRepos("shop", id, List.of("order-service"), Actor.PMO);
    dev.start("shop", id, Actor.DEV);
    SampleRepos.commit(order, "test", Map.of("A.md", "a\n"));
    git.run(order, "push", "-q", "origin", "test");
    git.run(order, "checkout", "-q", "test"); // the helper goes back to main
    git.run(order, "commit", "-q", "--amend", "-m", "amended after the push");
    Files.writeString(order.resolve("wip.txt"), "wip\n");

    tasks.setRepos("shop", id, List.of("order-service", "payment-service"), Actor.PMO);
    assertThatThrownBy(() -> dev.start("shop", id, Actor.DEV)).hasMessageContaining("order-service: ")
        .hasMessageContaining("local có 1 commit chưa push").hasMessageNotContaining("hint:");
    assertThat(dev.view("shop", id).repos()).extracting(TicketGitService.RepoView::repo)
        .containsExactlyInAnyOrder("order-service", "payment-service");
    assertThat(order.resolve("wip.txt")).exists();
  }
}
