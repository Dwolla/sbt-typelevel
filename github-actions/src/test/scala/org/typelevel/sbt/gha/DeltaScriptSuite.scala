/*
 * Copyright 2022 Typelevel
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.typelevel.sbt.gha

import java.io.File
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import scala.sys.process.Process
import scala.sys.process.ProcessLogger

private final case class Scratch(home: Path, consumerHome: Path, runnerTemp: Path)

class DeltaScriptSuite extends munit.FunSuite {

  private val bash: String = {
    val gitBash = new File("C:\\Program Files\\Git\\bin\\bash.exe")
    if (gitBash.exists) gitBash.getPath else "bash"
  }

  private val scratch: FunFixture[Scratch] = FunFixture[Scratch](
    setup = _ => Scratch(tempDir(), tempDir(), tempDir()),
    teardown = scratch =>
      List(scratch.home, scratch.consumerHome, scratch.runnerTemp).foreach(removeTree)
  )

  private def tempDir(): Path = Files.createTempDirectory("delta-script")

  private def removeTree(dir: Path): Unit = {
    def loop(file: File): Unit = {
      Option(file.listFiles).foreach(_.foreach(loop))
      file.delete()
      ()
    }
    loop(dir.toFile)
  }

  private def run(commands: List[String], home: Path, runnerTemp: Path): Unit = {
    val output = new StringBuffer
    val exitCode = Process(
      Seq(bash, "-eo", "pipefail", "-c", commands.mkString("\n")),
      home.toFile,
      "HOME" -> home.toString,
      "RUNNER_TEMP" -> runnerTemp.toString
    ).!(ProcessLogger(line => { output.append(line).append('\n'); () }))
    if (exitCode != 0)
      fail(s"bash exited with $exitCode running:\n${commands.mkString("\n")}\noutput:\n$output")
  }

  private def write(home: Path, relative: String, contents: String): Unit = {
    val file = home.resolve(relative)
    Files.createDirectories(file.getParent)
    Files.write(file, contents.getBytes(UTF_8))
    ()
  }

  private def read(home: Path, relative: String): Option[String] = {
    val file = home.resolve(relative)
    if (Files.exists(file)) Some(new String(Files.readAllBytes(file), UTF_8)) else None
  }

  scratch.test("a file created between the listings is packaged, and unpacking restores it") {
    s =>
      write(s.home, ".cache/coursier/a.jar", "a")
      run(DependenciesJob.listFilesBeforeResolving, s.home, s.runnerTemp)
      write(s.home, ".cache/coursier/b.jar", "b")
      write(s.home, ".sbt/boot/c.jar", "c")
      run(DependenciesJob.packageResolvedFiles, s.home, s.runnerTemp)
      run(DependenciesJob.unpackResolvedFiles, s.consumerHome, s.runnerTemp)
      assertEquals(read(s.consumerHome, ".cache/coursier/b.jar"), Some("b"))
      assertEquals(read(s.consumerHome, ".sbt/boot/c.jar"), Some("c"))
      assertEquals(read(s.consumerHome, ".cache/coursier/a.jar"), None)
  }

  scratch.test("lock files and ivydata properties are never packaged") { s =>
    run(DependenciesJob.listFilesBeforeResolving, s.home, s.runnerTemp)
    write(s.home, ".sbt/boot/sbt.boot.lock", "lock")
    write(s.home, ".ivy2/cache/x/ivydata-1.properties", "ivy")
    write(s.home, ".ivy2/cache/x/kept.jar", "kept")
    run(DependenciesJob.packageResolvedFiles, s.home, s.runnerTemp)
    run(DependenciesJob.unpackResolvedFiles, s.consumerHome, s.runnerTemp)
    assertEquals(read(s.consumerHome, ".sbt/boot/sbt.boot.lock"), None)
    assertEquals(read(s.consumerHome, ".ivy2/cache/x/ivydata-1.properties"), None)
    assertEquals(read(s.consumerHome, ".ivy2/cache/x/kept.jar"), Some("kept"))
  }

  scratch.test("nothing new means an empty archive that unpacks cleanly") { s =>
    write(s.home, ".cache/coursier/a.jar", "a")
    run(DependenciesJob.listFilesBeforeResolving, s.home, s.runnerTemp)
    run(DependenciesJob.packageResolvedFiles, s.home, s.runnerTemp)
    assertEquals(read(s.runnerTemp, "sbt-dependencies-files"), Some(""))
    run(DependenciesJob.unpackResolvedFiles, s.consumerHome, s.runnerTemp)
    assertEquals(read(s.consumerHome, ".cache/coursier/a.jar"), None)
  }
}
