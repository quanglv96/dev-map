package com.devmap.web;

import com.devmap.audit.AuditLog;
import com.devmap.config.FolderPicker;
import com.devmap.config.Project;
import com.devmap.config.ProjectConfig;
import com.devmap.config.ProjectService;
import com.devmap.config.ProjectService.RepoInput;
import com.devmap.config.RepoConfig;
import com.devmap.config.ServiceInfo;
import java.nio.file.Path;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class ProjectController {

  public record CreateProjectRequest(String name, String dataRoot, String color, List<RepoInput> repos) {
  }

  private final ProjectService service;
  private final AuditLog audit;
  private final FolderPicker picker;

  public ProjectController(ProjectService service, AuditLog audit, FolderPicker picker) {
    this.service = service;
    this.audit = audit;
    this.picker = picker;
  }

  @GetMapping("/projects")
  public List<Project> list() {
    return service.list();
  }

  @PostMapping("/projects")
  @ResponseStatus(HttpStatus.CREATED)
  public Project create(@RequestBody CreateProjectRequest req) {
    Path root = req.dataRoot() == null ? null : Path.of(req.dataRoot());
    return service.create(req.name(), root, req.color(), req.repos() == null ? List.of() : req.repos());
  }

  @GetMapping("/folders")
  public ProjectService.Folders folders(@RequestParam String path) {
    return service.folders(path);
  }

  public record Picked(String path) {
  }

  /** Opens the OS folder dialog; path is null when the PMO cancels. */
  @PostMapping("/folders/pick")
  public Picked pickFolder(@RequestParam(required = false) String start) {
    return new Picked(picker.pick(start));
  }

  @GetMapping("/projects/{name}")
  public Project get(@PathVariable String name) {
    return service.get(name);
  }

  @PutMapping("/projects/{name}/config")
  public Project update(@PathVariable String name, @RequestBody ProjectConfig config) {
    return service.update(name, config);
  }

  @DeleteMapping("/projects/{name}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void remove(@PathVariable String name) {
    service.remove(name);
  }

  /** Repos next to the project's repos that are not in DevMap yet; read-only. */
  @GetMapping("/projects/{name}/repos/new")
  public List<RepoConfig> newRepos(@PathVariable String name) {
    return service.newRepos(name);
  }

  public record RepoFolder(String path) {
  }

  /** FR-51: a repo of the project already on this machine. */
  @PostMapping("/projects/{name}/repos/{repo}/locate")
  public Project locateRepo(@PathVariable String name, @PathVariable String repo, @RequestBody RepoFolder req) {
    return service.locateRepo(name, repo, req.path());
  }

  /** FR-51: clone a repo of the project into req.path()/<repo>. */
  @PostMapping("/projects/{name}/repos/{repo}/clone")
  public Project cloneRepo(@PathVariable String name, @PathVariable String repo, @RequestBody RepoFolder req) {
    return service.cloneRepo(name, repo, req.path());
  }

  public record References(List<String> paths) {
  }

  /** D-70: folders outside the project's repos that agents may read, on this machine. */
  @GetMapping("/projects/{name}/references")
  public References references(@PathVariable String name) {
    return new References(service.references(name).values().stream().map(p -> p.toString().replace('\\', '/')).toList());
  }

  @PutMapping("/projects/{name}/references")
  public References setReferences(@PathVariable String name, @RequestBody References req) {
    return new References(service.setReferences(name, req.paths() == null ? List.of() : req.paths()));
  }

  /** NFR-10: the audit log of the project, newest first; ticket filters to one ticket. */
  @GetMapping("/projects/{name}/audit")
  public List<AuditLog.Entry> audit(@PathVariable String name, @RequestParam(required = false) String ticket,
      @RequestParam(defaultValue = "500") int limit) {
    return audit.read(Path.of(service.get(name).dataDir()), ticket == null || ticket.isBlank() ? null : ticket,
        Math.max(1, Math.min(limit, 5000)));
  }

  @GetMapping("/repos/scan")
  public List<RepoConfig> scanRepos(@RequestParam String path) {
    return service.scanRepos(path);
  }

  @GetMapping("/services/detect")
  public List<ServiceInfo> detect(@RequestParam String path) {
    return service.detectServices(path);
  }
}
