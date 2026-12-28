// Test-only Linux-PAM configuration for the isolated headless compositor. The library is
// built in the temporary home and loaded only by the test processes, never by the package.
#define _GNU_SOURCE
#include <fcntl.h>
#include <security/pam_appl.h>
#include <security/pam_ext.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static int isolated(void) {
    const char *runtime = getenv("XDG_RUNTIME_DIR");
    const char *home = getenv("HOME");
    return home && runtime && !strcmp(home, runtime) &&
           faccessat(AT_FDCWD, "isolated-waike-test", F_OK, 0) == 0;
}

int access(const char *file, int mode) {
    if (isolated() && (!strcmp(file, "/etc/pam.d/waike") ||
                       !strcmp(file, "/etc/pam.d/swaylock")))
        file = strrchr(file, '/') + 1;
    return faccessat(AT_FDCWD, file, mode, 0);
}

int pam_start(const char *service, const char *user, const struct pam_conv *conv,
              pam_handle_t **handle) {
    if (!isolated()) return PAM_SYSTEM_ERR;
    return pam_start_confdir(service, user, conv, getenv("HOME"), handle);
}

int pam_sm_authenticate(pam_handle_t *pamh, int flags, int argc, const char **argv) {
    (void)flags;
    if (!isolated() || argc != 1) return PAM_SYSTEM_ERR;
    char *response = NULL;
    int result = pam_prompt(pamh, PAM_PROMPT_ECHO_OFF, &response, "%s", "Test challenge");
    int ok = result == PAM_SUCCESS && response && !strcmp(response, argv[0]);
    free(response);
    if (!ok) return PAM_AUTH_ERR;
    // A one-character prompt must not be interpreted as a success event.
    response = NULL;
    result = pam_prompt(pamh, PAM_PROMPT_ECHO_OFF, &response, "%s", "A");
    ok = result == PAM_SUCCESS && response && !strcmp(response, "two");
    free(response);
    return ok ? PAM_SUCCESS : PAM_AUTH_ERR;
}

int pam_sm_setcred(pam_handle_t *pamh, int flags, int argc, const char **argv) {
    (void)pamh; (void)flags; (void)argc; (void)argv;
    return PAM_SUCCESS;
}
