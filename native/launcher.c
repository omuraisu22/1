// Tiny Java launcher: dlopen()s $JAVA_HOME/lib/libjli.so and calls JLI_Launch.
// Shipped as lib<name>.so inside the APK's native lib dir, which Android always allows to exec.
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef int (*JLI_Launch_t)(int argc, char **argv,
                            int jargc, const char **jargv,
                            int appclassc, const char **appclassv,
                            const char *fullversion, const char *dotversion,
                            const char *pname, const char *lname,
                            unsigned char javaargs, unsigned char cpwildcard,
                            unsigned char javaw, int ergo);

int main(int argc, char **argv) {
    const char *home = getenv("JAVA_HOME");
    if (!home) { fprintf(stderr, "[launcher] JAVA_HOME not set\n"); return 120; }
    const char *cands[] = { "/lib/libjli.so", "/lib/jli/libjli.so", "/lib/aarch64/jli/libjli.so",
                            "/lib/arm/jli/libjli.so", "/lib/amd64/jli/libjli.so", "/lib/i386/jli/libjli.so" };
    void *h = NULL;
    char path[4096], errs[8192] = "";
    for (size_t i = 0; i < sizeof(cands) / sizeof(cands[0]) && !h; i++) {
        snprintf(path, sizeof path, "%s%s", home, cands[i]);
        h = dlopen(path, RTLD_NOW | RTLD_GLOBAL);
        if (!h) {
            const char *e = dlerror();
            if (e && !strstr(e, "No such file") && !strstr(e, "not found")) {
                strncat(errs, e, sizeof errs - strlen(errs) - 2); strcat(errs, "\n");
            }
        }
    }
    if (!h) {
        fprintf(stderr, "[launcher] libjli.so を読み込めません:\n%s", errs[0] ? errs : "(libjli.so not found)\n");
        return 121;
    }
    JLI_Launch_t launch = (JLI_Launch_t) dlsym(h, "JLI_Launch");
    if (!launch) { fprintf(stderr, "[launcher] JLI_Launch not found: %s\n", dlerror()); return 122; }
    setvbuf(stdout, NULL, _IOLBF, 0);
    return launch(argc, argv, 0, NULL, 0, NULL, "1.8.0-internal", "1.8",
                  "java", "openjdk", 0, 1, 0, 1);
}
