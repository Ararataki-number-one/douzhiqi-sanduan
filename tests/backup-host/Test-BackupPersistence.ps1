[CmdletBinding()]
param(
    [string]$Toolchain = (Join-Path $PSScriptRoot '../../.local/toolchain')
)

$ErrorActionPreference = 'Stop'
$project = (Get-Item -LiteralPath (Join-Path $PSScriptRoot '../..')).FullName
$bin = Join-Path $Toolchain 'jdk-17.0.21.1+2/bin'
$platform = Join-Path $Toolchain 'android-sdk/platforms/android-35/android.jar'
$crypto = Join-Path $project '.local/backup-crypto/bcprov-jdk15to18-1.87.jar'
$app = Join-Path $project 'app/src/main/java/org/fingerprintphone/mvp'
$run = (New-Item -ItemType Directory -Force -Path (Join-Path $project ('.local/backup-persistence-host/' + [guid]::NewGuid()))).FullName
$classes = (New-Item -ItemType Directory -Path (Join-Path $run 'classes')).FullName
$state = (New-Item -ItemType Directory -Path (Join-Path $run 'state')).FullName

$stubs = @{
    'android/content/Context.java' = @'
package android.content;
import java.io.File;
public final class Context {
    public static final int MODE_PRIVATE = 0;
    private final SharedPreferences preferences;
    private final File storage;
    private final Context device;
    public Context(SharedPreferences preferences, SharedPreferences device, File storage) {
        this.preferences = preferences;
        this.storage = storage;
        this.device = device == null ? this : new Context(device, null, storage);
    }
    public Context getApplicationContext() { return this; }
    public Context createDeviceProtectedStorageContext() { return device; }
    public SharedPreferences getSharedPreferences(String name, int mode) { return preferences; }
    public File getNoBackupFilesDir() { return storage; }
}
'@
    'android/os/PersistableBundle.java' = @'
package android.os;
import java.util.HashMap;
public final class PersistableBundle {
    private final HashMap<String,String> data = new HashMap<>();
    public void putString(String key, String value) { data.put(key,value); }
    public String getString(String key) { return data.get(key); }
    public String getString(String key, String fallback) { return data.getOrDefault(key,fallback); }
}
'@
    'android/util/AtomicFile.java' = @'
package android.util;
import java.io.*;
public final class AtomicFile {
    private final File base;
    public AtomicFile(File base) { this.base = base; }
    public File getBaseFile() { return base; }
    public void delete() { throw new AssertionError("Unexpected write"); }
    public byte[] readFully() throws IOException { throw new AssertionError("Unexpected read"); }
    public FileOutputStream startWrite() throws IOException { throw new AssertionError("Unexpected write"); }
    public void finishWrite(FileOutputStream file) { throw new AssertionError("Unexpected write"); }
    public void failWrite(FileOutputStream file) { throw new AssertionError("Unexpected write"); }
}
'@
    'org/json/JSONException.java' = @'
package org.json;
public final class JSONException extends Exception {
    public JSONException(String failure) { super(failure); }
}
'@
    'org/json/JSONObject.java' = @'
package org.json;
import java.util.HashMap;
public final class JSONObject {
    private final HashMap<String,Object> values = new HashMap<>();
    public JSONObject put(String key, Object value) throws JSONException { values.put(key,value); return this; }
    public String getString(String key) throws JSONException { return (String)values.get(key); }
    public int getInt(String key) throws JSONException { return (Integer)values.get(key); }
    public boolean getBoolean(String key) throws JSONException { return (Boolean)values.get(key); }
}
'@
    'org/fingerprintphone/mvp/Dependencies.java' = @'
package org.fingerprintphone.mvp;
import android.content.Context;
import org.json.JSONObject;
final class PrivateProfileAccess { static boolean isEnabled(Context context) { return true; } }
final class RouteConfiguration { static RouteConfiguration fromJson(String input) { throw new AssertionError(); }
    JSONObject toJson() { throw new AssertionError(); } }
final class SignalComparison { enum KeyLevel { NO_KEY, HARDWARE, SOFTWARE, TEE, STRONGBOX, UNKNOWN } }
'@
}

$sources = foreach ($name in $stubs.Keys) {
    $path = Join-Path $run $name
    New-Item -ItemType Directory -Force -Path (Split-Path -Parent $path) | Out-Null
    Set-Content -LiteralPath $path -Value $stubs[$name] -Encoding utf8
    $path
}
$sources += @((Join-Path $app 'EnvironmentStore.java'),(Join-Path $app 'RouteStore.java'),
    (Join-Path $app 'EncryptedBackup.java'),(Join-Path $app 'BackupDocumentScope.java'),
    (Join-Path $PSScriptRoot 'BackupPersistenceCheck.java'),(Join-Path $PSScriptRoot 'EncryptedBackupCheck.java'))
$dependencies = @($platform,$crypto) -join [IO.Path]::PathSeparator
& (Join-Path $bin 'javac.exe') --release 17 -encoding UTF-8 -classpath $dependencies -d $classes @sources
if ($LASTEXITCODE) { throw 'Host regression source compilation failed.' }
$classpath = @($classes,$dependencies) -join [IO.Path]::PathSeparator
& (Join-Path $bin 'java.exe') -cp $classpath org.fingerprintphone.mvp.BackupPersistenceCheck $state
if ($LASTEXITCODE) { throw 'Backup persistence regression failed.' }
& (Join-Path $bin 'java.exe') -cp $classpath org.fingerprintphone.mvp.EncryptedBackupCheck
if ($LASTEXITCODE) { throw 'Backup encryption regression failed.' }
