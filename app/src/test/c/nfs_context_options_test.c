/*
 * Host test for nfs_apply_context_options(). Run by the Gradle task
 * testPipeDepth, which testDebugUnitTest and check depend on:
 *   ./gradlew :app:testPipeDepth
 * or directly:
 *   cc -Wall -Werror -I app/src/main/jni -o /tmp/nfs_context_options_test \
 *       app/src/test/c/nfs_context_options_test.c && /tmp/nfs_context_options_test
 */
#include <stdio.h>

struct nfs_context {
    int dircache;
    int autoreconnect;
    int retrans;
    int tcp_syncnt;
};

void nfs_set_dircache(struct nfs_context *nfs, int enabled) {
    nfs->dircache = enabled;
}

void nfs_set_autoreconnect(struct nfs_context *nfs, int num_retries) {
    nfs->autoreconnect = num_retries;
}

void nfs_set_retrans(struct nfs_context *nfs, int retrans) {
    nfs->retrans = retrans;
}

void nfs_set_tcp_syncnt(struct nfs_context *nfs, int v) {
    nfs->tcp_syncnt = v;
}

#include "nfs-context-options.h"

static int failures;

static void expect(const char *name, int actual, int expected) {
    if (actual != expected) {
        printf("FAIL %s: expected %d, got %d\n", name, expected, actual);
        failures++;
    } else {
        printf("ok   %s\n", name);
    }
}

int main(void) {
    struct nfs_context nfs = {-1, -1, -1, -1};
    nfs_apply_context_options(&nfs);
    expect("dircache off", nfs.dircache, 0);
    expect("one reconnect", nfs.autoreconnect, 1);
    expect("no retransmits", nfs.retrans, 0);
    expect("tcp syn count", nfs.tcp_syncnt, 3);
    if (failures != 0) {
        printf("%d failure(s)\n", failures);
        return 1;
    }
    printf("all passed\n");
    return 0;
}
