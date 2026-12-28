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

private[gha] object DependenciesJob {

  val JobId: String = "dependencies"
  val CacheStepId: String = "sbt-dependency-cache"
  val DownloadStepId: String = "download-sbt-dependencies"

  val CacheDirectories: List[String] =
    List(
      ".cache/coursier",
      "Library/Caches/Coursier",
      "AppData/Local/Coursier/Cache",
      ".ivy2/cache",
      ".sbt")

  val CacheMissed: String = s"steps.$CacheStepId.outputs.cache-hit != 'true'"

  private val KeyPrefix = s"sbt-dependencies-$${{ matrix.os }}-"

  private val CachePaths: String =
    (CacheDirectories.map("~/" + _) ++ List("!~/.sbt/*.lock", "!~/**/ivydata-*.properties"))
      .mkString("\n")

  private val SaveCondition: String =
    "github.event_name == 'push' && " +
      "startsWith(github.ref, 'refs/heads/') && " +
      "!startsWith(github.ref, 'refs/heads/update/') && " +
      CacheMissed

  def cacheKey(dependencyPatterns: Seq[String]): String =
    KeyPrefix + dependencyPatterns.map(p => s"'$p'").mkString(s"$${{ hashFiles(", ", ", ") }}")

  def restoreCache(dependencyPatterns: Seq[String]): WorkflowStep =
    WorkflowStep.Use(
      UseRef.Public("actions", "cache/restore", "v6"),
      name = Some("Restore sbt dependencies"),
      id = Some(CacheStepId),
      params = Map(
        "path" -> CachePaths,
        "key" -> cacheKey(dependencyPatterns),
        "restore-keys" -> KeyPrefix
      )
    )

  def saveCache(dependencyPatterns: Seq[String]): WorkflowStep =
    WorkflowStep.Use(
      UseRef.Public("actions", "cache/save", "v6"),
      name = Some("Save sbt dependencies"),
      cond = Some(SaveCondition),
      params = Map(
        "path" -> CachePaths,
        "key" -> cacheKey(dependencyPatterns)
      )
    )

  private val Directories: String = CacheDirectories.mkString(" ")

  private val ListFiles: String =
    s"find $Directories \\( -type f -o -type l \\) ! -name '*.lock' ! -name 'ivydata-*.properties' | LC_ALL=C sort"

  val listFilesBeforeResolving: List[String] =
    List(
      "cd \"$HOME\"",
      s"mkdir -p $Directories",
      s"""$ListFiles > "$$RUNNER_TEMP/sbt-dependencies-before""""
    )

  val packageResolvedFiles: List[String] =
    List(
      "cd \"$HOME\"",
      s"""$ListFiles > "$$RUNNER_TEMP/sbt-dependencies-after"""",
      """LC_ALL=C comm -13 "$RUNNER_TEMP/sbt-dependencies-before" "$RUNNER_TEMP/sbt-dependencies-after" > "$RUNNER_TEMP/sbt-dependencies-files"""",
      """tar -cf - -T "$RUNNER_TEMP/sbt-dependencies-files" > "$RUNNER_TEMP/sbt-dependencies.tar"""",
      """echo "Packaged $(wc -l < "$RUNNER_TEMP/sbt-dependencies-files" | tr -d ' ') files resolved by this job""""
    )

  val unpackResolvedFiles: List[String] =
    List("""tar -xf - -C "$HOME" < "$RUNNER_TEMP/sbt-dependencies.tar"""")

  private val ArtifactName = s"sbt-dependencies-$${{ matrix.os }}"

  def consumerSteps(dependencyPatterns: Seq[String]): List[WorkflowStep] =
    List(
      restoreCache(dependencyPatterns),
      WorkflowStep.Use(
        UseRef.Public("actions", "download-artifact", "v6"),
        name = Some("Download resolved dependencies"),
        id = Some(DownloadStepId),
        params = Map("name" -> ArtifactName, "path" -> s"$${{ runner.temp }}")
      ),
      WorkflowStep.Run(unpackResolvedFiles, name = Some("Unpack resolved dependencies"))
    )

  def withoutConsumerSteps(
      jobSetup: List[WorkflowStep],
      dependencyPatterns: Seq[String]): List[WorkflowStep] =
    jobSetup.filterNot(consumerSteps(dependencyPatterns).contains)

  def javaFor(os: String, javas: List[JavaSpec], exclusions: List[MatrixExclude]): JavaSpec = {
    def excluded(java: JavaSpec): Boolean = {
      val leg = Map("os" -> os, "java" -> java.render)
      exclusions.exists(_.matching.forall { case (key, value) => leg.get(key).contains(value) })
    }
    javas.find(java => !excluded(java)).getOrElse(javas.head)
  }

  def job(
      toolSetup: List[WorkflowStep],
      dependencyPatterns: Seq[String],
      resolveSteps: List[WorkflowStep],
      oses: List[String],
      javas: List[JavaSpec],
      exclusions: List[MatrixExclude]): WorkflowJob = {
    val legs = oses.map(os => os -> javaFor(os, javas, exclusions))
    val legJavas = javas.filter(java => legs.exists(_._2 == java))
    val otherLegs = for {
      (os, legJava) <- legs
      java <- legJavas
      if java != legJava
    } yield MatrixExclude(Map("java" -> java.render, "os" -> os))

    WorkflowJob(
      JobId,
      "Resolve Dependencies",
      toolSetup ++
        List(
          restoreCache(dependencyPatterns),
          WorkflowStep.Run(listFilesBeforeResolving, name = Some("List cached files"))
        ) ++
        resolveSteps.map { step =>
          step.withCond(
            Some(step.cond.fold(CacheMissed)(existing => s"$CacheMissed && ($existing)")))
        } ++
        List(
          saveCache(dependencyPatterns),
          WorkflowStep.Run(packageResolvedFiles, name = Some("Package resolved dependencies")),
          WorkflowStep.Use(
            UseRef.Public("actions", "upload-artifact", "v5"),
            name = Some("Upload resolved dependencies"),
            params = Map(
              "name" -> ArtifactName,
              "path" -> s"$${{ runner.temp }}/sbt-dependencies.tar",
              "retention-days" -> "1",
              "overwrite" -> "true"
            )
          )
        ),
      sbtStepPreamble = Nil,
      scalas = Nil,
      javas = legJavas,
      oses = oses,
      matrixFailFast = Some(false),
      matrixExcs = otherLegs
    )
  }

  def addTo(
      jobs: Seq[WorkflowJob],
      dependenciesJob: List[String] => WorkflowJob): Seq[WorkflowJob] = {
    val consumers = jobs.filter(_.steps.exists(_.id.contains(DownloadStepId)))
    if (consumers.isEmpty) jobs
    else
      dependenciesJob(consumers.flatMap(_.oses).distinct.toList) +:
        jobs.map { job =>
          if (consumers.contains(job)) job.withNeeds(job.needs :+ JobId) else job
        }
  }
}
