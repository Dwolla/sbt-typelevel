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
    (CacheDirectories.map("~/" + _) ++ List("!~/.sbt/*.lock", "!**/ivydata-*.properties"))
      .mkString("\n")

  private val SaveCondition: String =
    "github.event_name == 'push' && " +
      "github.ref == format('refs/heads/{0}', github.event.repository.default_branch) && " +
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
}
