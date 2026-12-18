package com.devmap.sync;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DataRepoLockTest {

  @Test
  void staleIndexLockIsRemovedFreshOneKept(@TempDir Path root) throws Exception {
    Path lock = Files.createDirectories(root.resolve(".git")).resolve("index.lock");
    Files.createFile(lock);
    DataRepo.clearStaleIndexLock(root);
    assertTrue(Files.exists(lock), "a lock just written may belong to a running git");

    Files.setLastModifiedTime(lock, FileTime.fromMillis(System.currentTimeMillis() - 120_000));
    DataRepo.clearStaleIndexLock(root);
    assertFalse(Files.exists(lock));
  }
}
