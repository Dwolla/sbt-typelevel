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

  private val patterns = Seq("**/*.sbt", "project/build.properties")

  private val cachePath = List(
    "~/.cache/coursier",
    "~/Library/Caches/Coursier",
    "~/AppData/Local/Coursier/Cache",
    "~/.ivy2/cache",
    "~/.sbt",
    "!~/.sbt/*.lock",
    "!**/ivydata-*.properties"
  ).mkString("\n")

  test("cache key is per matrix OS and hashes the dependency patterns") {
    assertEquals(
      DependenciesJob.cacheKey(patterns),
      s"sbt-dependencies-$${{ matrix.os }}-$${{ hashFiles('**/*.sbt', 'project/build.properties') }}"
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

  test("only a push to the default branch saves the cache, and only after a miss") {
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
            "github.event_name == 'push' && github.ref == format('refs/heads/{0}', github.event.repository.default_branch) && steps.sbt-dependency-cache.outputs.cache-hit != 'true'"
          )
        )
      case other => fail(s"expected a Use step, got $other")
    }
  }
}
