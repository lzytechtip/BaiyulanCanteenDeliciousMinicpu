ThisBuild / version := "1.0"
ThisBuild / scalaVersion := "2.13.14"
ThisBuild / organization := "edu.shanghaitech.dadao.baiyulancanteendelicious"

val spinalVersion = "1.12.3"
val spinalCore = "com.github.spinalhdl" %% "spinalhdl-core" % spinalVersion
val spinalLib = "com.github.spinalhdl" %% "spinalhdl-lib" % spinalVersion
val spinalIdslPlugin = compilerPlugin("com.github.spinalhdl" %% "spinalhdl-idsl-plugin" % spinalVersion)

// One sbt subproject per folder in hw/spinal/, matching the modules in build.sc.
def spinalProject(pkg: String) = Project(pkg, file(s"hw/spinal/$pkg"))
  .settings(
    Compile / scalaSource := baseDirectory.value,
    sourcesInBase := false,
    // Keep build output out of the source folder.
    target := (ThisBuild / baseDirectory).value / "target" / pkg,
    // Run from the repo root so paths like "hw/gen/..." in Config.scala resolve there.
    fork := true,
    run / baseDirectory := (ThisBuild / baseDirectory).value,
    libraryDependencies ++= Seq(spinalCore, spinalLib, spinalIdslPlugin)
  )

lazy val initial = spinalProject("initial")
lazy val fibcalculator = spinalProject("fibcalculator")
lazy val minicpu = spinalProject("minicpu")
lazy val soc = spinalProject("soc").dependsOn(minicpu)

lazy val root = (project in file("."))
  .aggregate(initial, fibcalculator, minicpu, soc)
  .settings(name := "minicpu")
