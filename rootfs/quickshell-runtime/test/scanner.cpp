#include <cassert>
#include <cstdio>

#include <QCoreApplication>
#include <QElapsedTimer>
#include <QFile>
#include <QTemporaryDir>
#include <dlfcn.h>

#include "scan.hpp"
namespace qs::log {
void initLogCategoryLevel(const char*, QtMsgType) {}
} // namespace qs::log
static void put(const QString& path, const char* bytes) {
	QFile f(path);
	if (!f.open(QFile::WriteOnly)) abort();
	f.write(bytes);
}
int main(int argc, char** argv) {
	QCoreApplication app(argc, argv);
	QTemporaryDir tmp;
	QDir root(tmp.path());
	put(root.filePath("shell.qml"), "//@ pragma OmarchyLoadPatch\nimport QtQuick\nItem {}\n");
	QmlScanner scanner(root);
	scanner.scanQmlRoot(root.filePath("shell.qml"));
	assert(scanner.omarchyLoadPatch);
	assert(scanner.fileIntercepts.value(root.filePath("shell.qml")).contains("import QtQuick 6.11"));
	for (int i = 0; i < 100; ++i) {
		const auto path = root.filePath("dir" + QString::number(i));
		QDir().mkpath(path);
		put(path + "/Thing.qml", "import QtQuick\nItem {}\n");
	}
	auto reset = (void (*)()) dlsym(RTLD_DEFAULT, "reset_counts");
	if (reset) reset();
	QElapsedTimer clock;
	clock.start();
	for (int i = 0; i < 4000; ++i)
		scanner.scanDir(QDir(root.filePath("dir" + QString::number(i % 100))));
	std::printf(
	    "real scanner: elapsed_us=%lld directories=%lld\n",
	    (long long) (clock.nsecsElapsed() / 1000),
	    (long long) scanner.scannedDirs.size()
	);
	auto show = (void (*)()) dlsym(RTLD_DEFAULT, "show_counts");
	if (show) show();
	const auto scanned = scanner.scannedDirs.size();
	const auto hashes = scanner.fileHashes;
	QFile::link(root.filePath("dir0"), root.filePath("alias"));
	scanner.scanDir(QDir(root.filePath("alias")));
	assert(scanner.scannedDirs.size() == scanned);
	assert(scanner.fileHashes == hashes);
	QDir filtered(root.filePath("dir0"));
	filtered.setNameFilters({"Missing*"});
	scanner.scanDir(filtered);
	assert(scanner.scannedDirs.size() == scanned + 1);
	put(root.filePath("dir0/New.qml"), "import QtQuick\nItem {}\n");
	scanner.scanDir(QDir(root.filePath("dir0")));
	assert(scanner.fileHashes == hashes);
	QmlScanner reload(root);
	reload.scanQmlRoot(root.filePath("shell.qml"));
	reload.scanDir(QDir(root.filePath("dir0")));
	assert(reload.fileHashes.contains(root.filePath("dir0/New.qml")));
	assert(
	    reload.fileIntercepts.value(root.filePath("dir0/New.qml")).contains("import QtQuick 6.11")
	);
	puts("PASS: same-path reuse, aliases, filters, fresh-generation reload and QtQuick rewriting");
}
