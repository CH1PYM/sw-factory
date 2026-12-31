// Kontrola stylu Kotlinu pro všechny služby naráz. Nastavení je v .editorconfig v kořeni.
// Spouští se přes ./dev.sh lint a ./dev.sh format.
repositories { mavenCentral() }

val ktlint = configurations.create("ktlint") {
	attributes { attribute(Bundling.BUNDLING_ATTRIBUTE, objects.named(Bundling.SHADOWED)) }
}

dependencies { ktlint("com.pinterest.ktlint:ktlint-cli:1.8.0") }

fun JavaExec.ktlint(vararg options: String) {
	classpath = ktlint
	mainClass = "com.pinterest.ktlint.Main"
	workingDir = file("../..")
	args(*options, "--relative", "*-service/src/**/*.kt", "network-simulator/src/**/*.kt")
	jvmArgs("--enable-native-access=ALL-UNNAMED", "--sun-misc-unsafe-memory-access=allow")
}

tasks.register<JavaExec>("check") { ktlint() }

tasks.register<JavaExec>("format") { ktlint("--format") }
