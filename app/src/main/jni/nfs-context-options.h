/*
 * Settings applied to every new libnfs context. This header does not include
 * libnfs: nfs_set_autoreconnect(), nfs_set_retrans(), nfs_set_tcp_syncnt() and
 * nfs_set_dircache() must be declared before it is included.
 */
#ifndef NFS_CONTEXT_OPTIONS_H
#define NFS_CONTEXT_OPTIONS_H

static inline void nfs_apply_context_options(struct nfs_context *nfs) {
    /*
     * -1 is libnfs's hard mount and retries forever. One reconnect covers a
     * dropped TCP session (Wi-Fi sleep, Unraid RST). retrans stays 0: with
     * retrans > 0 libnfs rearms the reconnect counter after every handshake
     * that completes, so a peer that accepts TCP and then stays silent never
     * fails the call. An unanswered RPC now ends at the timeout. tcp_syncnt 3
     * bounds a reconnect the host never answers (about fifteen seconds).
     */
    nfs_set_autoreconnect(nfs, 1);
    nfs_set_retrans(nfs, 0);
    nfs_set_tcp_syncnt(nfs, 3);
    /*
     * A cached directory is only checked against the directory's modification
     * time, which does not change when a file in it is written to, so listings
     * would keep showing the old size and date.
     */
    nfs_set_dircache(nfs, 0);
}

#endif
