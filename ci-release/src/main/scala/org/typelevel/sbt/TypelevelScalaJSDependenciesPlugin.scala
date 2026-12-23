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

package org.typelevel.sbt

import org.scalajs.sbtplugin.ScalaJSPlugin
import org.scalajs.sbtplugin.ScalaJSPlugin.autoImport._
import org.typelevel.sbt.gha.GenerativePlugin
import org.typelevel.sbt.gha.GenerativePlugin.autoImport._
import sbt.Keys._
import sbt._

object TypelevelScalaJSDependenciesPlugin extends AutoPlugin {

  override def requires = ScalaJSPlugin && GenerativePlugin

  override def trigger = allRequirements

  override def projectSettings = Seq(
    githubWorkflowResolveDependencies :=
      githubWorkflowResolveDependencies
        .dependsOn(Global / scalaJSLinkerImpl / fullClasspath)
        .value
  )

}
