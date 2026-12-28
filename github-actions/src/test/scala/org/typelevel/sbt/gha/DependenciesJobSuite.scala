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

class DependenciesJobSuite extends munit.FunSuite {

  private val patterns =
    Seq("**/*.sbt", "**/project/build.properties", "**/project/**.scala", "**/project/**.sbt")

  private val cachePath = List(
    "~/.cache/coursier",
    "~/Library/Caches/Coursier",
    "~/AppData/Local/Coursier/Cache",
    "~/.ivy2/cache",
    "~/.sbt",
    "!~/.sbt/*.lock",
    "!~/**/ivydata-*.properties"
  ).mkString("\n")

  test("cache key is per matrix OS and hashes the dependency patterns") {
    assertEquals(
      DependenciesJob.cacheKey(patterns),
      s"sbt-dependencies-$${{ matrix.os }}-$${{ hashFiles('**/*.sbt', '**/project/build.properties', '**/project/**.scala', '**/project/**.sbt') }}"
    )
  }

  test("restore falls back to the newest cache for the same OS") {
    DependenciesJob.restoreCache(patterns) match {
      case use: WorkflowStep.Use =>
        assertEquals(use.ref, UseRef.Public("actions", "cache/restore", "v6"))
        assertEquals(use.id, Some("sbt-dependency-cache"))
        assertEquals(
          use.params,
          Map(
            "key" -> DependenciesJob.cacheKey(patterns),
            "restore-keys" -> s"sbt-dependencies-$${{ matrix.os }}-",
            "path" -> cachePath
          )
        )
      case other => fail(s"expected a Use step, got $other")
    }
  }

  test(
    "a push to any branch but a Scala Steward update branch saves the cache, and only after a miss") {
    DependenciesJob.saveCache(patterns) match {
      case use: WorkflowStep.Use =>
        assertEquals(use.ref, UseRef.Public("actions", "cache/save", "v6"))
        assertEquals(
          use.params,
          Map("key" -> DependenciesJob.cacheKey(patterns), "path" -> cachePath)
        )
        assertEquals(
          use.cond,
          Some(
            "github.event_name == 'push' && startsWith(github.ref, 'refs/heads/') && !startsWith(github.ref, 'refs/heads/update/') && steps.sbt-dependency-cache.outputs.cache-hit != 'true'"
          )
        )
      case other => fail(s"expected a Use step, got $other")
    }
  }

  private val upload: WorkflowStep = WorkflowStep.Use(
    UseRef.Public("actions", "upload-artifact", "v5"),
    name = Some("Upload resolved dependencies"),
    params = Map(
      "name" -> s"sbt-dependencies-$${{ matrix.os }}",
      "path" -> s"$${{ runner.temp }}/sbt-dependencies.tar",
      "retention-days" -> "1",
      "overwrite" -> "true"
    )
  )

  private def job(resolveSteps: List[WorkflowStep]): WorkflowJob =
    DependenciesJob.job(
      List(WorkflowStep.CheckoutFull),
      patterns,
      resolveSteps,
      List("ubuntu-22.04", "windows-latest"),
      List(JavaSpec.temurin("17"), JavaSpec.temurin("21")),
      Nil
    )

  test(
    "the job restores, lists, resolves on a miss, saves, packages, and uploads, in that order") {
    val resolve = WorkflowStep.Sbt(List("+update"), name = Some("Resolve"), preamble = false)
    assertEquals(
      job(List(resolve)).steps.map(step => (step.name, step.id)),
      List(
        (Some("Checkout current branch (full)"), None),
        (Some("Restore sbt dependencies"), Some("sbt-dependency-cache")),
        (Some("List cached files"), None),
        (Some("Resolve"), None),
        (Some("Save sbt dependencies"), None),
        (Some("Package resolved dependencies"), None),
        (Some("Upload resolved dependencies"), None)
      )
    )
  }

  test("resolve steps run only on a cache miss and keep their own conditions") {
    val unconditional = WorkflowStep.Run(List("a"), name = Some("a"))
    val conditional =
      WorkflowStep.Run(List("b"), name = Some("b"), cond = Some("matrix.java == 'x'"))
    val resolved = job(List(unconditional, conditional)).steps.collect {
      case step if step.name.exists(Set("a", "b")) => step.cond
    }
    assertEquals(
      resolved,
      List(
        Some(DependenciesJob.CacheMissed),
        Some(s"${DependenciesJob.CacheMissed} && (matrix.java == 'x')")
      )
    )
  }

  test("the job packages the delta and uploads this OS's archive") {
    val steps = job(Nil).steps
    def commandsOf(stepName: String): Option[List[String]] =
      steps.collectFirst {
        case run: WorkflowStep.Run if run.name.contains(stepName) => run.commands
      }
    assertEquals(
      commandsOf("List cached files"),
      Some(DependenciesJob.listFilesBeforeResolving))
    assertEquals(
      commandsOf("Package resolved dependencies"),
      Some(DependenciesJob.packageResolvedFiles)
    )
    assertEquals(steps.last, upload)
  }

  test("consumers restore, download this OS's artifact, then unpack") {
    assertEquals(
      DependenciesJob.consumerSteps(patterns),
      List(
        DependenciesJob.restoreCache(patterns),
        WorkflowStep.Use(
          UseRef.Public("actions", "download-artifact", "v6"),
          name = Some("Download resolved dependencies"),
          id = Some("download-sbt-dependencies"),
          params = Map(
            "name" -> s"sbt-dependencies-$${{ matrix.os }}",
            "path" -> s"$${{ runner.temp }}"
          )
        ),
        WorkflowStep
          .Run(DependenciesJob.unpackResolvedFiles, name = Some("Unpack resolved dependencies"))
      )
    )
  }

  test("the job's setup is the user's job setup without the consumer steps") {
    val userStep = WorkflowStep.Run(List("echo before"), name = Some("Before"))
    val userStep2 = WorkflowStep.Run(List("echo after"), name = Some("After"))
    val jobSetup = (userStep :: DependenciesJob.consumerSteps(patterns)) :+ userStep2
    assertEquals(
      DependenciesJob.withoutConsumerSteps(jobSetup, patterns),
      List(userStep, userStep2))
  }

  test("the job has one leg per OS, the first Java, no Scala axis, and no preamble") {
    val j = job(Nil)
    assertEquals(j.id, "dependencies")
    assertEquals(j.name, "Resolve Dependencies")
    assertEquals(j.oses, List("ubuntu-22.04", "windows-latest"))
    assertEquals(j.javas, List(JavaSpec.temurin("17")))
    assertEquals(j.matrixExcs, Nil)
    assertEquals(j.scalas, Nil)
    assertEquals(j.sbtStepPreamble, Nil)
  }

  test("one OS failing to resolve doesn't cancel the other OSes") {
    assertEquals(job(Nil).matrixFailFast, Some(false))
  }

  private val temurin8 = JavaSpec.temurin("8")
  private val temurin17 = JavaSpec.temurin("17")
  private val temurin21 = JavaSpec.temurin("21")
  private val javas = List(temurin8, temurin17, temurin21)

  private def excluding(pairs: (String, String)*): MatrixExclude =
    MatrixExclude(Map(pairs: _*))

  test("with no exclusions every OS gets the first Java") {
    assertEquals(
      List("ubuntu-22.04", "macos-latest").map(DependenciesJob.javaFor(_, javas, Nil)),
      List(temurin8, temurin8))
  }

  test("an OS whose first Java is excluded gets the next Java the build runs there") {
    val exclusions = List(
      excluding("java" -> temurin8.render, "os" -> "macos-latest"),
      excluding("java" -> temurin17.render, "os" -> "windows-2022")
    )
    assertEquals(
      List("ubuntu-22.04", "macos-latest", "windows-2022").map(
        DependenciesJob.javaFor(_, javas, exclusions)),
      List(temurin8, temurin17, temurin8)
    )
  }

  test("an exclusion that also names another matrix key doesn't count") {
    val exclusions =
      List(excluding("java" -> temurin8.render, "os" -> "macos-latest", "scala" -> "2.13"))
    assertEquals(DependenciesJob.javaFor("macos-latest", javas, exclusions), temurin8)
  }

  test("an OS that excludes every Java falls back to the first Java") {
    val exclusions = javas.map(java => excluding("java" -> java.render, "os" -> "macos-latest"))
    assertEquals(DependenciesJob.javaFor("macos-latest", javas, exclusions), temurin8)
  }

  test("each OS gets exactly one leg, on its own Java") {
    val oses = List("ubuntu-22.04", "macos-latest", "windows-2022")
    val j = DependenciesJob.job(
      Nil,
      patterns,
      Nil,
      oses,
      javas,
      List(excluding("java" -> temurin8.render, "os" -> "macos-latest")))
    val legs = for {
      os <- j.oses
      java <- j.javas
      leg = Map("os" -> os, "java" -> java.render)
      if !j.matrixExcs.exists(_.matching.toSet.subsetOf(leg.toSet))
    } yield (os, java)
    assertEquals(j.javas, List(temurin8, temurin17))
    assertEquals(
      legs,
      List(
        ("ubuntu-22.04", temurin8),
        ("macos-latest", temurin17),
        ("windows-2022", temurin8)
      )
    )
  }

  private def consumer(id: String, oses: List[String]): WorkflowJob =
    WorkflowJob(
      id,
      id,
      WorkflowStep.CheckoutFull :: DependenciesJob.consumerSteps(patterns),
      oses = oses)

  private def validate(oses: List[String]): WorkflowJob =
    WorkflowJob(
      "validate-steward",
      "Validate Steward",
      List(WorkflowStep.CheckoutFull),
      oses = oses)

  private def dependenciesJob(oses: List[String]): WorkflowJob =
    WorkflowJob(DependenciesJob.JobId, "Resolve Dependencies", Nil, oses = oses)

  private def addTo(jobs: WorkflowJob*): Seq[WorkflowJob] =
    DependenciesJob.addTo(jobs, dependenciesJob)

  test("consumers wait for the dependency job; other jobs don't") {
    val build = consumer("build", List("ubuntu-22.04"))
    val result = addTo(build, validate(List("ubuntu-22.04")))
    assertEquals(
      result.map(job => (job.id, job.needs)),
      List(("dependencies", Nil), ("build", List("dependencies")), ("validate-steward", Nil))
    )
  }

  test("consumers keep the needs they already had") {
    val build = consumer("build", List("ubuntu-22.04")).withNeeds(List("other"))
    assertEquals(addTo(build).last.needs, List("other", "dependencies"))
  }

  test("the dependency job covers every OS a consumer runs on, once each, in order") {
    val result = addTo(
      consumer("build", List("ubuntu-22.04", "windows-2022")),
      consumer("test", List("ubuntu-22.04")),
      consumer("custom", List("macos-14"))
    )
    assertEquals(result.head.oses, List("ubuntu-22.04", "windows-2022", "macos-14"))
  }

  test("a job that doesn't set up sbt adds no OS") {
    val result = addTo(
      consumer("build", List("ubuntu-22.04")),
      validate(List("ubuntu-24.04-arm"))
    )
    assertEquals(result.head.oses, List("ubuntu-22.04"))
  }

  test("no consumers means no dependency job") {
    val jobs = List(validate(List("ubuntu-22.04")))
    assertEquals(DependenciesJob.addTo(jobs, dependenciesJob), jobs)
  }

  test("the dependency job comes first") {
    val build = consumer("build", List("ubuntu-22.04"))
    assertEquals(addTo(build).map(_.id), List("dependencies", "build"))
  }
}
