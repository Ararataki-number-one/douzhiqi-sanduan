package org.fingerprintphone.mvp;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class UpdateActivity extends Activity {
    private static final int PICK_APK = 1;
    private static final int INSTALL_APK = 2;
    private static final String UPDATE_SOURCE = "github_update_source_v1";
    private static final String REPOSITORY_KEY = "repository";
    private static final String SELECT_PROMPT = "请选择本地升级 APK。验证通过后，可交由 Android 安装器确认。";
    private static final String VERIFIED_PROMPT = "升级包已通过验证。请核对版本和 SHA-256，再交给系统安装器。";
    private static final String PERMISSION_PROMPT = "请在系统设置中为斗之气三段确认安装权限，返回后再点安装。";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private LinearLayout candidateCard;
    private TextView currentVersion;
    private TextView message;
    private TextView restrictionText;
    private TextView candidateLabel;
    private TextView candidateVersion;
    private TextView hashLabel;
    private TextView hash;
    private Button choose;
    private Button install;
    private Button permission;
    private TextView githubRepositoryLabel;
    private TextView githubReleaseLabel;
    private Button githubSettings;
    private Button githubPrivate;
    private Button githubBrowser;
    private Button githubCheck;
    private Button githubDownload;
    private String githubRepository;
    private GitHubReleases.Release githubRelease;
    private UpdateVerifier.Artifact ready;
    private boolean readyFromGitHub;
    private File installingFile;
    private Uri installerUri;
    private boolean foreground;
    private boolean busy;
    private boolean permissionNeeded;
    private String savedReadyFile;
    private String status = SELECT_PROMPT;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        githubRepository = readGitHubRepository();
        LinearLayout content = UiTheme.scaffold(this, "版本与更新",
                "校验包名、原签名与版本递增，保留既有环境配置。", true);

        LinearLayout localCard = UiTheme.card(this, content);
        LinearLayout verRow = new LinearLayout(this);
        verRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams vrParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        vrParams.bottomMargin = dp(8);
        localCard.addView(verRow, vrParams);
        TextView verHeading = UiTheme.cardHeading(this, "当前版本", 16f, UiTheme.INK);
        verRow.addView(verHeading, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        currentVersion = UiTheme.chip(this, "", UiTheme.Tone.NEUTRAL);
        verRow.addView(currentVersion);

        message = UiTheme.banner(this, localCard, status, UiTheme.Tone.INFO);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        restrictionText = UiTheme.banner(this, localCard, "", UiTheme.Tone.DANGER);
        choose = UiTheme.button(this, localCard, "选择本地升级包",
                UiTheme.ButtonStyle.SECONDARY, this::pickApk);
        UiTheme.trimLastBottomMargin(localCard);

        candidateCard = UiTheme.card(this, content, UiTheme.BORDER_ACCENT);
        LinearLayout candHead = new LinearLayout(this);
        candHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams chParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        chParams.bottomMargin = dp(6);
        candidateCard.addView(candHead, chParams);
        candidateLabel = new TextView(this);
        candidateLabel.setText("待安装版本");
        candidateLabel.setTextSize(16.5f);
        candidateLabel.setLetterSpacing(-0.015f);
        candidateLabel.setTypeface(UiTheme.TYPE_SEMIBOLD);
        UiTheme.crisp(candidateLabel);
        candidateLabel.setTextColor(UiTheme.primaryInk(this));
        candHead.addView(candidateLabel, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        candHead.addView(UiTheme.pill(this, "原签名已核验", UiTheme.Tone.OK));

        candidateVersion = UiTheme.tabular(UiTheme.text(this, candidateCard, "", 15f, UiTheme.INK));
        candidateVersion.setTypeface(UiTheme.TYPE_SEMIBOLD);
        LinearLayout hashBox = UiTheme.insetBox(this, candidateCard);
        hashLabel = UiTheme.text(this, hashBox, "SHA-256", 12f, UiTheme.INK_MUTED);
        hashLabel.setTypeface(UiTheme.TYPE_SEMIBOLD);
        UiTheme.crisp(hashLabel);
        hash = UiTheme.mono(UiTheme.text(this, hashBox, "", 12.5f, UiTheme.INK));
        hash.setTextIsSelectable(true);
        UiTheme.trimLastBottomMargin(hashBox);
        install = UiTheme.button(this, candidateCard, "交给系统安装器",
                UiTheme.ButtonStyle.PRIMARY, this::prepareInstall);
        permission = UiTheme.button(this, candidateCard, "打开安装权限设置",
                UiTheme.ButtonStyle.LIST_ROW_EXTERNAL, this::openInstallSettings);
        UiTheme.trimLastBottomMargin(candidateCard);

        LinearLayout githubCard = UiTheme.card(this, content);
        LinearLayout ghHead = new LinearLayout(this);
        ghHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams ghParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ghParams.bottomMargin = dp(8);
        githubCard.addView(ghHead, ghParams);
        TextView githubHeading = UiTheme.cardHeading(this, getText(R.string.github_update_heading), 16f, UiTheme.INK);
        githubHeading.setAccessibilityHeading(true);
        ghHead.addView(githubHeading, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ghHead.addView(UiTheme.chip(this, "免令牌公开源", UiTheme.Tone.NEUTRAL));

        LinearLayout repoBox = UiTheme.insetBox(this, githubCard);
        githubRepositoryLabel = UiTheme.text(this, repoBox, "", 13f, UiTheme.INK);
        githubRepositoryLabel.setTypeface(UiTheme.TYPE_SEMIBOLD);
        UiTheme.crisp(githubRepositoryLabel);
        githubRepositoryLabel.setSingleLine(true);
        githubRepositoryLabel.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        UiTheme.text(this, repoBox, getText(R.string.github_update_hint), 12f, UiTheme.INK_SECONDARY);
        UiTheme.trimLastBottomMargin(repoBox);

        githubReleaseLabel = UiTheme.banner(this, githubCard, "", UiTheme.Tone.OK);
        githubCheck = UiTheme.button(this, githubCard, getString(R.string.github_update_check),
                UiTheme.ButtonStyle.PRIMARY, this::checkGitHub);
        githubDownload = UiTheme.button(this, githubCard, getString(R.string.github_update_download),
                UiTheme.ButtonStyle.TONAL, this::downloadGitHub);
        githubBrowser = UiTheme.button(this, githubCard, getString(R.string.github_update_browser),
                UiTheme.ButtonStyle.LIST_ROW_EXTERNAL, this::openGitHub);
        githubPrivate = UiTheme.button(this, githubCard, getString(R.string.github_update_private),
                UiTheme.ButtonStyle.LIST_ROW, this::promptPrivateGitHubToken);
        githubSettings = UiTheme.button(this, githubCard, getString(R.string.github_update_settings),
                UiTheme.ButtonStyle.LIST_ROW, this::configureGitHub);
        UiTheme.trimLastBottomMargin(githubCard);
        if (state != null) restoreInstallation(state);
    }

    private void restoreInstallation(Bundle state) {
        installingFile = StagedApkProvider.existingFile(this, state.getString("installerFile"));
        if (installingFile != null) {
            installerUri = StagedApkProvider.uriFor(this, installingFile);
            status = "请在 Android 安装器中确认升级。";
            return;
        }
        File file = StagedApkProvider.existingFile(this, state.getString("verifiedFile"));
        String sha = state.getString("verifiedSha");
        long version = state.getLong("verifiedVersion");
        if (state.getBoolean("verifiedGitHub") && !githubRepository.equals(state.getString("verifiedRepo"))) {
            UpdateVerifier.remove(file);
            return;
        }
        if (file != null && sha != null && sha.matches("[a-f0-9]{64}") && version > 0) {
            // prepareInstall re-reads the APK, signature, admin and hash before granting its URI.
            ready = new UpdateVerifier.Artifact(file, state.getString("verifiedName"), version, sha);
            readyFromGitHub = state.getBoolean("verifiedGitHub");
            permissionNeeded = state.getBoolean("permissionNeeded");
            status = permissionNeeded ? PERMISSION_PROMPT : VERIFIED_PROMPT;
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (installingFile != null) state.putString("installerFile", installingFile.getName());
        if (ready != null) {
            savedReadyFile = ready.file().getName();
            state.putString("verifiedFile", savedReadyFile);
            state.putString("verifiedSha", ready.sha256());
            state.putLong("verifiedVersion", ready.versionCode());
            state.putString("verifiedName", ready.versionName());
            state.putBoolean("verifiedGitHub", readyFromGitHub);
            if (readyFromGitHub) state.putString("verifiedRepo", githubRepository);
            state.putBoolean("permissionNeeded", permissionNeeded);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        currentVersion.setText(installedVersion());
        if (permissionNeeded && getPackageManager().canRequestPackageInstalls()) {
            permissionNeeded = false;
            status = VERIFIED_PROMPT;
        }
        render();
    }

    @Override
    protected void onPause() {
        foreground = false;
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        if (isFinishing() || ready == null || !ready.file().getName().equals(savedReadyFile)) clearReady();
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == INSTALL_APK) {
            closeInstaller();
            status = result == RESULT_OK ? "系统安装器已完成处理。请重新打开查看当前版本。"
                    : "系统安装未完成。可重新选择升级包。";
            currentVersion.setText(installedVersion());
            render();
        } else if (request == PICK_APK) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                verify(data.getData());
            } else {
                render();
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void pickApk() {
        if (profileBlock() != null || busy || installingFile != null) return;
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*")
                .putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try {
            startActivityForResult(picker, PICK_APK);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            status = "当前资料无法打开系统文件选择器。";
            render();
        }
    }

    private String readGitHubRepository() {
        try {
            String stored = getSharedPreferences(UPDATE_SOURCE, MODE_PRIVATE).getString(
                    REPOSITORY_KEY, getString(R.string.github_update_default_repository));
            return stored == null || stored.trim().isEmpty() ? "" : GitHubReleases.normalizeRepository(stored);
        } catch (IllegalArgumentException | ClassCastException invalid) {
            return "";
        }
    }

    private boolean canUseGitHub() {
        return !busy && installingFile == null && profileBlock() == null;
    }

    private void configureGitHub() {
        if (!canUseGitHub()) return;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(4));
        EditText input = new EditText(this);
        input.setHint(R.string.github_update_input_hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(256)});
        input.setText(githubRepository);
        UiTheme.addLabeledInput(this, form, "仓库路径（owner/repo 或 GitHub 链接）", input);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.github_update_settings)
                .setView(form)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.github_update_save, null)
                .create();
        dialog.setOnShowListener(ignored -> {
            UiTheme.tintDialogButtons(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (!canUseGitHub()) {
                    dialog.dismiss();
                    return;
                }
                String repository;
                try {
                    String typed = input.getText().toString().trim();
                    repository = typed.isEmpty() ? "" : GitHubReleases.normalizeRepository(typed);
                } catch (IllegalArgumentException invalid) {
                    input.setError(getText(R.string.github_update_input_invalid));
                    TactileMotion.shakeError(input);
                    return;
                }
                if (!getSharedPreferences(UPDATE_SOURCE, MODE_PRIVATE).edit()
                        .putString(REPOSITORY_KEY, repository).commit()) {
                    input.setError(getText(R.string.github_update_save_failed));
                    return;
                }
                if (!githubRepository.equals(repository)) {
                    githubRelease = null;
                    if (readyFromGitHub) clearReady();
                }
                githubRepository = repository;
                status = getString(R.string.github_update_saved);
                dialog.dismiss();
                render();
            });
        });
        dialog.show();
    }

    private void openGitHub() {
        if (!canUseGitHub() || githubRepository.isEmpty()) return;
        String[] repository = githubRepository.split("/", 2);
        Uri page = new Uri.Builder().scheme("https").authority("github.com")
                .appendPath(repository[0]).appendPath(repository[1]).appendPath("releases").build();
        Intent request = new Intent(Intent.ACTION_VIEW, page).addCategory(Intent.CATEGORY_BROWSABLE);
        int flags = PackageManager.MATCH_DEFAULT_ONLY | PackageManager.GET_RESOLVED_FILTER;
        for (ResolveInfo browser : getPackageManager().queryIntentActivities(request, flags)) {
            ActivityInfo activity = browser.activityInfo;
            if (browser.filter == null || browser.filter.countDataAuthorities() != 0
                    || !isCurrentProfileHandler(activity)) continue;
            try {
                startActivity(request.setComponent(new ComponentName(activity.packageName, activity.name)));
                return;
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                // Another browser installed in this Android profile may be available.
            }
        }
        status = getString(R.string.github_update_no_browser);
        render();
    }

    private void checkGitHub() {
        if (!canUseGitHub() || githubRepository.isEmpty()) return;
        String requested = githubRepository;
        githubRelease = null;
        busy = true;
        status = getString(R.string.github_update_checking);
        render();
        worker.execute(() -> {
            GitHubReleases.Release release = null;
            try {
                release = GitHubReleases.fetch(requested);
            } catch (IOException | RuntimeException unavailable) {
                // Use an in-app summary and keep the browser route available, including for private repositories.
            }
            GitHubReleases.Release found = release;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                busy = false;
                githubRelease = requested.equals(githubRepository) && profileBlock() == null ? found : null;
                status = getString(githubRelease == null ? R.string.github_update_lookup_failed
                        : githubRelease.sha256() == null ? R.string.github_update_no_digest
                        : R.string.github_update_release_found);
                render();
            });
        });
    }

    private void promptPrivateGitHubToken() {
        if (!canUseGitHub() || githubRepository.isEmpty()) return;
        String repository = githubRepository;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), dp(4));
        form.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        UiTheme.text(this, form, getString(R.string.github_update_token_guidance, repository),
                13.5f, UiTheme.INK_SECONDARY);

        EditText input = new EditText(this);
        input.setHint(R.string.github_update_token_hint);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(257)});
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        UiTheme.addLabeledInput(this, form, "细粒度只读令牌（仅本次使用）", input);

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.github_update_private)
                .setView(form)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.github_update_private_submit, null)
                .create();
        dialog.setOnDismissListener(ignored -> input.getText().clear());
        dialog.setOnShowListener(ignored -> {
            if (dialog.getWindow() != null) {
                dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            }
            UiTheme.tintDialogButtons(dialog);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                if (!canUseGitHub() || !repository.equals(githubRepository)) {
                    dialog.dismiss();
                    return;
                }
                String token = input.getText().toString().trim();
                input.getText().clear();
                if (!GitHubReleases.isFineGrainedToken(token)) {
                    input.setError(getText(R.string.github_update_token_invalid));
                    TactileMotion.shakeError(input);
                    return;
                }
                dialog.dismiss();
                downloadPrivateGitHub(repository, token);
            });
        });
        dialog.show();
    }

    private void downloadPrivateGitHub(String repository, String token) {
        stageCandidate(true, () -> {
            try {
                GitHubReleases.Release release = GitHubReleases.fetch(repository, token);
                return stageGitHubAsset(release, token);
            } catch (IOException unavailable) {
                throw new UpdateVerifier.Rejection(getString(R.string.github_update_private_download_failed));
            }
        });
    }

    private void downloadGitHub() {
        GitHubReleases.Release release = githubRelease;
        if (!canUseGitHub() || release == null || release.sha256() == null) return;
        stageCandidate(true, () -> stageGitHubAsset(release, null));
    }

    private UpdateVerifier.Artifact stageGitHubAsset(GitHubReleases.Release release, String token)
            throws IOException, UpdateVerifier.Rejection {
        if (release == null) throw new IOException("GitHub release unavailable");
        if (release.sha256() == null) {
            throw new UpdateVerifier.Rejection(getString(R.string.github_update_no_digest));
        }
        UpdateVerifier.Artifact staged = null;
        try (InputStream apk = token == null ? GitHubReleases.openAsset(release)
                : GitHubReleases.openAsset(release, token)) {
            staged = UpdateVerifier.stageDownloaded(getApplicationContext(), apk, release.sha256());
        } catch (IOException | RuntimeException failed) {
            if (staged != null) UpdateVerifier.remove(staged.file());
            throw failed;
        }
        return staged;
    }

    private void verify(Uri source) {
        stageCandidate(false, () -> UpdateVerifier.stage(getApplicationContext(), source));
    }

    private void stageCandidate(boolean fromGitHub, CandidateSource source) {
        if (busy || installingFile != null) return;
        clearReady();
        if (profileBlock() != null) {
            render();
            return;
        }
        busy = true;
        status = fromGitHub ? getString(R.string.github_update_downloading)
                : "正在验证 APK 的包名、签名、版本和完整性…";
        render();
        worker.execute(() -> {
            UpdateVerifier.Artifact artifact = null;
            String failure = null;
            try {
                artifact = source.stage();
            } catch (UpdateVerifier.Rejection rejected) {
                failure = rejected.getMessage();
            } catch (IOException | RuntimeException unavailable) {
                failure = fromGitHub ? getString(R.string.github_update_download_failed)
                        : "无法读取升级包，或文件已损坏。";
            }
            UpdateVerifier.Artifact verified = artifact;
            String error = failure;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    if (verified != null) UpdateVerifier.remove(verified.file());
                    return;
                }
                busy = false;
                ready = verified;
                readyFromGitHub = fromGitHub && verified != null;
                status = verified == null ? error : VERIFIED_PROMPT;
                render();
            });
        });
    }

    @FunctionalInterface
    private interface CandidateSource {
        UpdateVerifier.Artifact stage() throws UpdateVerifier.Rejection, IOException;
    }

    private void prepareInstall() {
        if (busy || ready == null || installBlock() != null) return;
        if (!getPackageManager().canRequestPackageInstalls()) {
            permissionNeeded = true;
            status = PERMISSION_PROMPT;
            render();
            return;
        }
        busy = true;
        status = "正在复核已验证的 APK…";
        render();
        UpdateVerifier.Artifact artifact = ready;
        worker.execute(() -> {
            String failure = null;
            try {
                UpdateVerifier.recheck(getApplicationContext(), artifact);
            } catch (UpdateVerifier.Rejection rejected) {
                failure = rejected.getMessage();
            }
            String error = failure;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                busy = false;
                if (error != null) {
                    clearReady();
                    status = error;
                    render();
                } else if (foreground) {
                    handOff(artifact);
                } else {
                    status = VERIFIED_PROMPT;
                    render();
                }
            });
        });
    }

    @SuppressWarnings("deprecation")
    private void handOff(UpdateVerifier.Artifact artifact) {
        if (installBlock() != null) {
            status = VERIFIED_PROMPT;
            render();
            return;
        }
        if (!getPackageManager().canRequestPackageInstalls()) {
            permissionNeeded = true;
            status = PERMISSION_PROMPT;
            render();
            return;
        }

        Uri uri = StagedApkProvider.uriFor(this, artifact);
        Intent request = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, StagedApkProvider.APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(Intent.EXTRA_RETURN_RESULT, true);
        ComponentName installer = findInstaller(request);
        if (installer == null) {
            status = "当前资料没有可用的系统 APK 安装器。";
            render();
            return;
        }
        try {
            startActivityForResult(request.setComponent(installer), INSTALL_APK);
            installingFile = artifact.file();
            installerUri = uri;
            ready = null;
            readyFromGitHub = false;
            status = "请在 Android 安装器中确认升级。";
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            status = "系统安装器无法打开此升级包。";
        }
        render();
    }

    private ComponentName findInstaller(Intent request) {
        PackageManager packages = getPackageManager();
        for (ResolveInfo resolved : packages.queryIntentActivities(request,
                PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_SYSTEM_ONLY)) {
            ActivityInfo activity = resolved.activityInfo;
            if (isCurrentProfileHandler(activity)
                    && packages.checkPermission(Manifest.permission.INSTALL_PACKAGES, activity.packageName)
                    == PackageManager.PERMISSION_GRANTED) {
                return new ComponentName(activity.packageName, activity.name);
            }
        }
        return null;
    }

    private static boolean isCurrentProfileHandler(ActivityInfo activity) {
        return activity != null && activity.applicationInfo != null && activity.exported && activity.enabled
                && activity.applicationInfo.enabled && !"android".equals(activity.packageName)
                && UserHandle.getUserHandleForUid(activity.applicationInfo.uid).equals(Process.myUserHandle());
    }

    private void openInstallSettings() {
        if (installBlock() != null || ready == null) {
            render();
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", getPackageName(), null)).setPackage("com.android.settings"));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            status = "当前资料没有可用的系统安装权限页面。";
            render();
        }
    }

    private String profileBlock() {
        UserManager users = getSystemService(UserManager.class);
        if (users == null || !users.isUserUnlocked()) return "当前 Android 资料未就绪。";
        if (users.isManagedProfile() && !new ProfileGate(this).isBoundWorkProfile()) {
            return "请在已绑定的专用工作资料中操作。";
        }
        return null;
    }

    private String installBlock() {
        String profile = profileBlock();
        if (profile != null) return profile;
        UserManager users = getSystemService(UserManager.class);
        if (users.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS)) {
            return "当前资料的 Android 策略禁止安装应用。";
        }
        if (users.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
                || users.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)) {
            return "当前资料的 Android 策略禁止从本地 APK 安装。";
        }
        return null;
    }

    private void clearReady() {
        if (ready != null) {
            UpdateVerifier.remove(ready.file());
            ready = null;
        }
        permissionNeeded = false;
        readyFromGitHub = false;
    }

    private void closeInstaller() {
        if (installerUri != null) {
            revokeUriPermission(installerUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            installerUri = null;
        }
        UpdateVerifier.remove(installingFile);
        installingFile = null;
    }

    private void render() {
        String restriction = installBlock();
        boolean hideRedundantPrompt = restriction != null && SELECT_PROMPT.equals(status);
        message.setVisibility(hideRedundantPrompt ? View.GONE : View.VISIBLE);
        message.setText(status);
        UiTheme.Tone statusTone = ready != null || status.equals(getString(R.string.github_update_release_found))
                ? UiTheme.Tone.OK
                : permissionNeeded || status.contains("无法") || status.contains("未完成") || status.contains("必须")
                || status.contains("不匹配") || status.contains("无效")
                ? UiTheme.Tone.WARN : UiTheme.Tone.INFO;
        UiTheme.applyBannerTone(this, message, statusTone);

        String restrictionDisplay = restriction == null ? ""
                : (restriction.endsWith("。") ? restriction.substring(0, restriction.length() - 1) : restriction)
                + "；仍可在此验包，或切回个人侧安装。";
        restrictionText.setText(restrictionDisplay);
        UiTheme.applyBannerTone(this, restrictionText, UiTheme.Tone.WARN);
        restrictionText.setVisibility(restriction == null ? View.GONE : View.VISIBLE);
        boolean githubAvailable = canUseGitHub();
        choose.setEnabled(githubAvailable);
        boolean repositoryConfigured = !githubRepository.isEmpty();
        githubRepositoryLabel.setText(repositoryConfigured
                ? getString(R.string.github_update_repository, githubRepository)
                : getString(R.string.github_update_not_configured));
        githubSettings.setEnabled(githubAvailable);
        githubPrivate.setEnabled(githubAvailable && repositoryConfigured);
        githubBrowser.setEnabled(githubAvailable && repositoryConfigured);
        githubCheck.setEnabled(githubAvailable && repositoryConfigured);
        githubReleaseLabel.setVisibility(githubRelease == null ? View.GONE : View.VISIBLE);
        if (githubRelease != null) {
            githubReleaseLabel.setText(getString(githubRelease.prerelease()
                    ? R.string.github_update_prerelease_label : R.string.github_update_release_label,
                    githubRelease.tag()));
        }
        boolean downloadAvailable = githubRelease != null && githubRelease.sha256() != null;
        githubDownload.setVisibility(downloadAvailable ? View.VISIBLE : View.GONE);
        githubDownload.setEnabled(githubAvailable && repositoryConfigured && downloadAvailable);
        boolean verified = ready != null;
        candidateCard.setVisibility(verified ? View.VISIBLE : View.GONE);
        for (View details : new View[]{candidateLabel, candidateVersion, hashLabel, hash}) {
            details.setVisibility(verified ? View.VISIBLE : View.GONE);
        }
        if (verified) {
            candidateVersion.setText(versionText(ready.versionName(), ready.versionCode()));
            hash.setText(ready.sha256());
        }
        boolean mayInstall = verified && restriction == null;
        install.setVisibility(mayInstall ? View.VISIBLE : View.GONE);
        install.setEnabled(mayInstall && !busy);
        permission.setVisibility(mayInstall && permissionNeeded ? View.VISIBLE : View.GONE);
        permission.setEnabled(!busy);
        UiTheme.trimLastBottomMargin(candidateCard);
        if (githubCheck.getParent() instanceof LinearLayout ghParent) {
            UiTheme.trimLastBottomMargin(ghParent);
        }
    }

    private String installedVersion() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return versionText(info.versionName, info.getLongVersionCode());
        } catch (PackageManager.NameNotFoundException unavailable) {
            return "无法读取当前版本";
        }
    }

    private static String versionText(String label, long code) {
        String version = label == null || label.trim().isEmpty() ? "版本" : label;
        return version + " · 构建 " + code;
    }

    private int dp(float value) {
        return UiTheme.dp(this, value);
    }
}
