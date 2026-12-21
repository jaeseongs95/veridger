@echo off
rem deploy\veridger-updater.cmd: least-privilege Windows host updater triggered by Scheduled Task VeridgerUpdater-<name>
rem when ledger-admin-web stages release JARs and writes C:\ProgramData\<name>\etc\update\request.properties.
rem Security model: never trusts SHA256SUMS from the service-writable directory, checks ReparsePoint on every segment
rem (including dangling symlinks/junctions), enforces a monotonic version floor against SYSTEM-owned .installed-version,
rem holds the service-writable folders etc\update and etc\update\staged open (without FILE_SHARE_DELETE, so that neither can be
rem renamed, deleted or swapped for a junction while the updater runs) and reads, copies, deletes and writes the files in them
rem only through handles that were checked (a regular file, no reparse point, one link, the expected final path),
rem copies request.properties and staged JARs into a SYSTEM-private temp directory before fetching authoritative
rem SHA256SUMS and its SSH signature over HTTPS-only allowlisted redirects from the pinned repository, verifying the
rem signature with the pinned release key and then every digest, backs up
rem existing JARs, restarts WinSW services, and verifies both /healthz endpoints.
rem The compiler of the handle helper and the signature check write only into that SYSTEM-private directory (TMP and TEMP point to it).
rem Schema updates require a database backup. JAR-only rollback ends when the database migration begins.
setlocal EnableExtensions DisableDelayedExpansion
rem Windows PowerShell 5.1 below gets no PSModulePath from the caller: PowerShell 7 hands down a module path of its own, in which
rem 5.1 cannot load its built-in modules (Get-FileHash, for one); without the variable 5.1 takes its default module path.
set "PSModulePath="
rem The programs of Windows that this script runs come from the folder of the cmd.exe that runs it (__APPDIR__, which no
rem variable of the caller sets; that is the system folder), never from SystemRoot or the PATH: the script may run with
rem administrator rights, and the environment of its caller chooses no program for it. The programs it starts get the
rem Windows folder above that folder as SystemRoot and windir.
set "__APPDIR__="
set "VU_SYS32=%__APPDIR__:~0,-1%"
if not exist "%VU_SYS32%\WindowsPowerShell\v1.0\powershell.exe" (echo veridger-updater.cmd: the folder of cmd.exe, %VU_SYS32%, is not the system folder of Windows& exit /b 1)
for %%I in ("%VU_SYS32%\..") do set "SystemRoot=%%~fI"
set "windir=%SystemRoot%"
set "VU_NAME=%~1"
set "VU_MCP_PORT=%~2"
set "VU_ADMIN_PORT=%~3"
set "VU_REPO=%~4"
if "%VU_NAME%"=="" set "VU_NAME=veridger"
if "%VU_MCP_PORT%"=="" set "VU_MCP_PORT=8765"
if "%VU_ADMIN_PORT%"=="" set "VU_ADMIN_PORT=8865"
if "%VU_REPO%"=="" set "VU_REPO=jaeseongs95/veridger"
set "VU_SELF=%~f0"
rem The PowerShell part runs from a new folder that gets an access list of its own when it is made (no inherited entry; full
rem control for SYSTEM and Administrators when elevated, else SYSTEM and the user), checked before the part is written into it:
rem below ProgramData every user could otherwise write into the folder of a script that runs with administrator rights.
"%VU_SYS32%\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -ExecutionPolicy Bypass -Command "$s=[System.IO.File]::ReadAllText($env:VU_SELF,[System.Text.Encoding]::UTF8); $m='#'+'__VERIDGER_UPDATER_PS__'; $i=$s.IndexOf($m); $b=[Environment]::GetFolderPath('LocalApplicationData'); if(-not $b -or -not (Test-Path -LiteralPath $b)){$b=[Environment]::GetFolderPath('CommonApplicationData')}; $d=[System.IO.Path]::Combine($b,'veridger-ps-'+[guid]::NewGuid().ToString('N')); $u=[System.Security.Principal.WindowsIdentity]::GetCurrent(); $o=if((New-Object System.Security.Principal.WindowsPrincipal($u)).IsInRole([System.Security.Principal.WindowsBuiltInRole]::Administrator)){New-Object System.Security.Principal.SecurityIdentifier('S-1-5-32-544')}else{$u.User}; $y=New-Object System.Security.Principal.SecurityIdentifier('S-1-5-18'); $a=New-Object System.Security.AccessControl.DirectorySecurity; $a.SetAccessRuleProtection($true,$false); $a.SetOwner($o); foreach($p in @($y,$o)){$a.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule($p,'FullControl','ContainerInherit,ObjectInherit','None','Allow')))}; if(Test-Path -LiteralPath $d){[Console]::Error.WriteLine('veridger-updater.cmd: the folder for the PowerShell part exists already'); exit 1}; [System.IO.Directory]::CreateDirectory($d,$a)|Out-Null; $f=[System.IO.Path]::Combine($d,'run.ps1'); try{$c=Get-Acl -LiteralPath $d; if(((Get-Item -LiteralPath $d -Force).Attributes -band [System.IO.FileAttributes]::ReparsePoint) -or -not $c.AreAccessRulesProtected -or $c.GetOwner([System.Security.Principal.SecurityIdentifier]).Value -ne $o.Value -or @($c.GetAccessRules($true,$true,[System.Security.Principal.SecurityIdentifier])|Where-Object{$_.IsInherited -or @($y.Value,$o.Value) -notcontains $_.IdentityReference.Value}).Count -gt 0){[Console]::Error.WriteLine('veridger-updater.cmd: the folder for the PowerShell part did not get an access list of its own'); exit 1}; [System.IO.File]::WriteAllText($f,$s.Substring($i+$m.Length),[System.Text.Encoding]::UTF8); $global:LASTEXITCODE=0; & $f; exit $LASTEXITCODE} finally{Remove-Item -LiteralPath $d -Recurse -Force -ErrorAction SilentlyContinue}"
exit /b %ERRORLEVEL%
#__VERIDGER_UPDATER_PS__
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
Add-Type -AssemblyName System.IO.Compression.FileSystem

$name = $env:VU_NAME
$mcpPort = [int]$env:VU_MCP_PORT
$adminPort = [int]$env:VU_ADMIN_PORT
$repo = $env:VU_REPO
if ($name -notmatch '^[a-z][a-z0-9-]{0,22}$' -or $name.EndsWith('-')) { throw 'Invalid instance name' }
if ($mcpPort -lt 1 -or $mcpPort -gt 65535 -or $adminPort -lt 1 -or $adminPort -gt 65535) { throw 'Invalid port' }
if ($repo -notmatch '^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$') { throw 'Invalid pinned repository' }

$homeDir = 'C:\ProgramData\' + $name
$etcDir = Join-Path $homeDir 'etc'
$lib = Join-Path $homeDir 'lib'
$upd = Join-Path $etcDir 'update'
$staged = Join-Path $upd 'staged'
$reqFile = Join-Path $upd 'request.properties'

function Test-IsReparse($p) {
  $it = Get-Item -LiteralPath $p -Force -ErrorAction SilentlyContinue
  return ($null -ne $it) -and (($it.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)
}

# The early look: the path is only read here, to decide that there is nothing to do or that the layout is refused. Nothing is
# changed through a path in the folders that the service can write (etc\update and below); from the helper below on, every
# operation there goes through a pinned folder and a checked handle.
foreach ($seg in @($homeDir, $lib, $etcDir, $upd, $staged, $reqFile)) {
  if (Test-IsReparse $seg) {
    Write-Error ('Refused reparse point: ' + $seg)
    exit 1
  }
}
if (-not (Test-Path -LiteralPath $reqFile -PathType Leaf)) { exit 0 }

$lockPath = Join-Path $lib '.host-update.lock'
if (Test-IsReparse $lockPath) { throw 'Refused reparse point at the updater lock' }
try {
  $lock = [System.IO.File]::Open($lockPath, 'OpenOrCreate', 'ReadWrite', 'None')
} catch [System.IO.IOException] {
  exit 0
}

# --- begin pinned file helpers
# The service (LocalService) can modify etc\update and everything below it: it can delete a file there and put a directory
# junction of the same name in its place. SYSTEM therefore never works on a path in those folders. VeridgerPinnedFolder holds a
# folder open with a share mode that has no FILE_SHARE_DELETE (the folder cannot be renamed, deleted or replaced by a junction
# while it is held; a file inside it can still be created, renamed and deleted by the service), checks on the handle that it is a
# folder, no reparse point, and that its final path is the expected one, and then does every operation on a child through a
# handle that is opened without following a link (FILE_FLAG_OPEN_REPARSE_POINT) and checked: a regular file, no reparse point,
# one link, and the final path is the folder and the name. A file that fails a check is neither read nor deleted. The code is C#
# 5, the one that Windows PowerShell 5.1 compiles. Win32 references: CreateFileW, GetFileInformationByHandle,
# GetFinalPathNameByHandleW, SetFileInformationByHandle with FILE_DISPOSITION_INFO (FileDispositionInfo = 4), MoveFileExW.
$pinSource = @'
using System;
using System.ComponentModel;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using Microsoft.Win32.SafeHandles;

public sealed class VeridgerPinnedFolder : IDisposable
{
    private const uint GenericRead = 0x80000000;
    private const uint GenericWrite = 0x40000000;
    private const uint DeleteAccess = 0x00010000;
    private const uint ReadAttributesAccess = 0x00000080;
    private const uint ShareRead = 1;
    private const uint ShareWrite = 2;
    private const uint ShareAny = 7;
    private const uint DispositionCreateNew = 1;
    private const uint DispositionOpenExisting = 3;
    private const uint FlagBackupSemantics = 0x02000000;
    private const uint FlagOpenReparsePoint = 0x00200000;
    private const uint AttributeDirectory = 0x00000010;
    private const uint AttributeReparsePoint = 0x00000400;
    private const int FileDispositionInfoClass = 4;
    private const uint ReplaceExisting = 1;
    private const int ErrorFileNotFound = 2;
    private const int ErrorPathNotFound = 3;

    [StructLayout(LayoutKind.Sequential)]
    private struct FileTime
    {
        public uint Low;
        public uint High;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct ByHandleFileInformation
    {
        public uint FileAttributes;
        public FileTime CreationTime;
        public FileTime LastAccessTime;
        public FileTime LastWriteTime;
        public uint VolumeSerialNumber;
        public uint FileSizeHigh;
        public uint FileSizeLow;
        public uint NumberOfLinks;
        public uint FileIndexHigh;
        public uint FileIndexLow;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct FileDispositionInformation
    {
        public byte DeleteFile;
    }

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern SafeFileHandle CreateFileW(string fileName, uint desiredAccess, uint shareMode, IntPtr securityAttributes, uint creationDisposition, uint flagsAndAttributes, IntPtr templateFile);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool GetFileInformationByHandle(SafeFileHandle file, out ByHandleFileInformation information);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern uint GetFinalPathNameByHandleW(SafeFileHandle file, StringBuilder path, uint length, uint flags);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool SetFileInformationByHandle(SafeFileHandle file, int informationClass, ref FileDispositionInformation information, uint size);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool MoveFileExW(string existingName, string newName, uint flags);

    private readonly SafeFileHandle handle;
    private readonly string folder;

    private VeridgerPinnedFolder(SafeFileHandle handle, string folder)
    {
        this.handle = handle;
        this.folder = folder;
    }

    public string Folder
    {
        get { return folder; }
    }

    public static VeridgerPinnedFolder Open(string expectedPath)
    {
        SafeFileHandle opened = CreateFileW(expectedPath, GenericRead, ShareRead | ShareWrite, IntPtr.Zero, DispositionOpenExisting, FlagBackupSemantics | FlagOpenReparsePoint, IntPtr.Zero);
        if (opened.IsInvalid)
        {
            int error = Marshal.GetLastWin32Error();
            opened.Dispose();
            throw new Win32Exception(error, "Cannot open the folder " + expectedPath);
        }
        bool kept = false;
        try
        {
            ByHandleFileInformation information = ReadInformation(opened);
            if ((information.FileAttributes & AttributeDirectory) == 0)
            {
                throw new IOException("Not a folder: " + expectedPath);
            }
            if ((information.FileAttributes & AttributeReparsePoint) != 0)
            {
                throw new IOException("Refused reparse point: " + expectedPath);
            }
            string finalPath = FinalPath(opened);
            if (!SamePath(finalPath, expectedPath))
            {
                throw new IOException("Refused reparse point: " + expectedPath + " resolves to " + finalPath);
            }
            kept = true;
            return new VeridgerPinnedFolder(opened, finalPath);
        }
        finally
        {
            if (!kept)
            {
                opened.Dispose();
            }
        }
    }

    public void Dispose()
    {
        handle.Dispose();
    }

    // DELETED, MISSING, NOT_REGULAR (a folder, a reparse point, a file with other links, or another path) or ERROR:<reason>.
    public string DeleteChild(string name)
    {
        SafeFileHandle file = null;
        long size = 0;
        string state = "OK";
        try
        {
            file = OpenRegular(name, DeleteAccess | ReadAttributesAccess, ShareRead, out size, out state);
        }
        catch (Win32Exception problem)
        {
            return "ERROR:" + problem.Message;
        }
        if (file == null)
        {
            return state;
        }
        using (file)
        {
            FileDispositionInformation disposition = new FileDispositionInformation();
            disposition.DeleteFile = 1;
            if (!SetFileInformationByHandle(file, FileDispositionInfoClass, ref disposition, (uint)Marshal.SizeOf(typeof(FileDispositionInformation))))
            {
                return "ERROR:" + new Win32Exception(Marshal.GetLastWin32Error()).Message;
            }
        }
        return "DELETED";
    }

    // OK, MISSING, NOT_REGULAR or TOO_LARGE. The destination is a new file (CreateNew) in a folder that only SYSTEM can write.
    public string CopyChild(string name, string destination, long maxBytes)
    {
        long size;
        string state;
        SafeFileHandle file = OpenRegular(name, GenericRead, ShareRead, out size, out state);
        if (file == null)
        {
            return state;
        }
        using (file)
        {
            if (size > maxBytes)
            {
                return "TOO_LARGE";
            }
            using (FileStream input = new FileStream(file, FileAccess.Read, 65536, false))
            using (FileStream output = new FileStream(destination, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            {
                byte[] buffer = new byte[65536];
                long total = 0;
                int count = input.Read(buffer, 0, buffer.Length);
                while (count > 0)
                {
                    total += count;
                    if (total > maxBytes)
                    {
                        return "TOO_LARGE";
                    }
                    output.Write(buffer, 0, count);
                    count = input.Read(buffer, 0, buffer.Length);
                }
            }
        }
        return "OK";
    }

    // Creates a new file (CREATE_NEW, a link of that name is not followed: the call fails) and writes the content.
    public void WriteNewChild(string name, byte[] content)
    {
        CheckName(name);
        string full = folder + "\\" + name;
        SafeFileHandle created = CreateFileW(full, GenericWrite, 0, IntPtr.Zero, DispositionCreateNew, FlagOpenReparsePoint, IntPtr.Zero);
        if (created.IsInvalid)
        {
            int error = Marshal.GetLastWin32Error();
            created.Dispose();
            throw new Win32Exception(error, "Cannot create " + name);
        }
        using (created)
        {
            if (!SamePath(FinalPath(created), full))
            {
                throw new IOException("Refused, the new file resolves to another path: " + name);
            }
            using (FileStream output = new FileStream(created, FileAccess.Write, 4096, false))
            {
                output.Write(content, 0, content.Length);
                output.Flush(true);
            }
        }
    }

    // MISSING, FILE, FOLDER or REPARSE (the entry itself, a link is not followed).
    public string InspectChild(string name)
    {
        CheckName(name);
        SafeFileHandle entry = CreateFileW(folder + "\\" + name, ReadAttributesAccess, ShareAny, IntPtr.Zero, DispositionOpenExisting, FlagBackupSemantics | FlagOpenReparsePoint, IntPtr.Zero);
        if (entry.IsInvalid)
        {
            int error = Marshal.GetLastWin32Error();
            entry.Dispose();
            if (error == ErrorFileNotFound || error == ErrorPathNotFound)
            {
                return "MISSING";
            }
            throw new Win32Exception(error, "Cannot inspect " + name);
        }
        using (entry)
        {
            ByHandleFileInformation information = ReadInformation(entry);
            if ((information.FileAttributes & AttributeReparsePoint) != 0)
            {
                return "REPARSE";
            }
            if ((information.FileAttributes & AttributeDirectory) != 0)
            {
                return "FOLDER";
            }
            return "FILE";
        }
    }

    // Renames a file of this folder over another name of it (an existing file is replaced, a folder is refused by Windows).
    public void ReplaceChild(string fromName, string toName)
    {
        CheckName(fromName);
        CheckName(toName);
        if (!MoveFileExW(folder + "\\" + fromName, folder + "\\" + toName, ReplaceExisting))
        {
            throw new Win32Exception(Marshal.GetLastWin32Error(), "Cannot replace " + toName);
        }
    }

    private SafeFileHandle OpenRegular(string name, uint access, uint share, out long size, out string state)
    {
        CheckName(name);
        size = 0;
        state = "OK";
        string full = folder + "\\" + name;
        SafeFileHandle file = CreateFileW(full, access, share, IntPtr.Zero, DispositionOpenExisting, FlagBackupSemantics | FlagOpenReparsePoint, IntPtr.Zero);
        if (file.IsInvalid)
        {
            int error = Marshal.GetLastWin32Error();
            file.Dispose();
            if (error == ErrorFileNotFound || error == ErrorPathNotFound)
            {
                state = "MISSING";
                return null;
            }
            throw new Win32Exception(error, "Cannot open " + name);
        }
        bool kept = false;
        try
        {
            ByHandleFileInformation information = ReadInformation(file);
            bool regular = (information.FileAttributes & (AttributeDirectory | AttributeReparsePoint)) == 0
                && information.NumberOfLinks == 1
                && SamePath(FinalPath(file), full);
            if (!regular)
            {
                state = "NOT_REGULAR";
                return null;
            }
            size = ((long)information.FileSizeHigh << 32) | information.FileSizeLow;
            kept = true;
            return file;
        }
        finally
        {
            if (!kept)
            {
                file.Dispose();
            }
        }
    }

    private static void CheckName(string name)
    {
        if (string.IsNullOrEmpty(name) || name == "." || name == ".." || name.IndexOfAny(new char[] { '\\', '/', ':', '*', '?', '"', '<', '>', '|' }) >= 0)
        {
            throw new ArgumentException("Invalid file name: " + name);
        }
    }

    private static ByHandleFileInformation ReadInformation(SafeFileHandle file)
    {
        ByHandleFileInformation information;
        if (!GetFileInformationByHandle(file, out information))
        {
            throw new Win32Exception(Marshal.GetLastWin32Error());
        }
        return information;
    }

    private static string FinalPath(SafeFileHandle file)
    {
        StringBuilder text = new StringBuilder(1024);
        uint length = GetFinalPathNameByHandleW(file, text, (uint)text.Capacity, 0);
        if (length == 0)
        {
            throw new Win32Exception(Marshal.GetLastWin32Error());
        }
        if (length >= text.Capacity)
        {
            text = new StringBuilder((int)length + 1);
            length = GetFinalPathNameByHandleW(file, text, (uint)text.Capacity, 0);
            if (length == 0 || length >= text.Capacity)
            {
                throw new IOException("The final path of a handle could not be read");
            }
        }
        string result = text.ToString();
        if (result.StartsWith("\\\\?\\UNC\\", StringComparison.Ordinal))
        {
            return "\\\\" + result.Substring(8);
        }
        if (result.StartsWith("\\\\?\\", StringComparison.Ordinal))
        {
            return result.Substring(4);
        }
        return result;
    }

    private static bool SamePath(string left, string right)
    {
        return string.Equals(left.TrimEnd('\\'), right.TrimEnd('\\'), StringComparison.OrdinalIgnoreCase);
    }
}
'@

# Initialize-PinnedHelper <folder only SYSTEM can write>: compiles the helper. The compiler writes its temporary files to TMP and
# TEMP, so they point to that folder first; the folder of the process of SYSTEM (C:\Windows\Temp) is writable for every user.
function Initialize-PinnedHelper($tempDir) {
  $env:TMP = $tempDir
  $env:TEMP = $tempDir
  if ($null -eq ('VeridgerPinnedFolder' -as [type])) {
    Add-Type -TypeDefinition $pinSource -Language CSharp
  }
}

function Open-PinnedFolder($path) {
  try { return [VeridgerPinnedFolder]::Open($path) } catch { throw $_.Exception.GetBaseException().Message }
}

# Copy-PinnedFile <pinned folder> <name> <new file in the work folder> <max bytes>: OK, MISSING, NOT_REGULAR or TOO_LARGE.
function Copy-PinnedFile($pin, $childName, $destination, $maxBytes) {
  try { return $pin.CopyChild($childName, $destination, [long]$maxBytes) } catch { throw $_.Exception.GetBaseException().Message }
}

# Remove-PinnedFile <pinned folder> <name>: DELETED, MISSING, NOT_REGULAR or ERROR:<reason>; it never throws and never deletes
# anything that is not a regular file with one link directly in the pinned folder.
function Remove-PinnedFile($pin, $childName) {
  try { return $pin.DeleteChild($childName) } catch { return 'ERROR:' + $_.Exception.GetBaseException().Message }
}

function Remove-RequestFile {
  if ($null -ne $updPin) { $null = Remove-PinnedFile $updPin 'request.properties' }
}

# Write-Status: a new file (CREATE_NEW) in the pinned etc\update, renamed over status.properties. A status.properties that is a
# folder or a reparse point is left alone and nothing is written.
function Write-Status($st, $ver, $detail) {
  if ($null -eq $updPin) { return }
  $clean = ([string]$detail).Replace([string][char]13, ' ').Replace([string][char]10, ' ').Replace('\', '\\')
  $now = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
  $lines = @("state=$st", "targetVersion=$ver", "updatedAt=$now", "detail=$clean")
  $content = [System.Text.UTF8Encoding]::new($false).GetBytes(($lines -join [Environment]::NewLine) + [Environment]::NewLine)
  $target = $updPin.InspectChild('status.properties')
  if ($target -eq 'REPARSE' -or $target -eq 'FOLDER') { return }
  $tmpName = '.status-' + [guid]::NewGuid().ToString('N') + '.tmp'
  $updPin.WriteNewChild($tmpName, $content)
  try {
    $updPin.ReplaceChild($tmpName, 'status.properties')
  } catch {
    $null = Remove-PinnedFile $updPin $tmpName
    throw
  }
}
# --- end pinned file helpers

function Invoke-HttpsDownload($url, $dest, $maxBytes) {
  $allowed = @('github.com', 'objects.githubusercontent.com', 'release-assets.githubusercontent.com')
  $cur = [Uri]$url
  for ($hop = 0; $hop -le 3; $hop++) {
    if ($cur.Scheme -ne 'https' -or $cur.UserInfo -or ($cur.Port -ne 443 -and -not $cur.IsDefaultPort) -or ($allowed -notcontains $cur.Host.ToLowerInvariant())) {
      throw ('Disallowed download URI: ' + $cur.Host)
    }
    $req = [System.Net.HttpWebRequest]::Create($cur)
    $req.AllowAutoRedirect = $false
    $req.Timeout = 20000
    $req.ReadWriteTimeout = 20000
    $req.UserAgent = 'Veridger-Host-Updater'
    $resp = $null
    try {
      $resp = [System.Net.HttpWebResponse]$req.GetResponse()
    } catch [System.Net.WebException] {
      if ($_.Exception.Response) { $resp = [System.Net.HttpWebResponse]$_.Exception.Response } else { throw }
    }
    try {
      $code = [int]$resp.StatusCode
      if ($code -ge 300 -and $code -lt 400) {
        $loc = $resp.Headers['Location']
        if (-not $loc) { throw 'Redirect missing Location' }
        $cur = [Uri]::new($cur, $loc)
        continue
      }
      if ($code -lt 200 -or $code -ge 300) { throw ('HTTP ' + $code + ' downloading ' + $cur.Host) }
      $inStream = $resp.GetResponseStream()
      $outStream = [System.IO.File]::Create($dest)
      try {
        $buf = New-Object byte[] 16384
        $tot = 0L
        while (($n = $inStream.Read($buf, 0, $buf.Length)) -gt 0) {
          $tot += $n
          if ($tot -gt $maxBytes) { throw 'Download exceeds size limit' }
          $outStream.Write($buf, 0, $n)
        }
      } finally {
        $outStream.Dispose()
        $inStream.Dispose()
      }
      return
    } finally {
      if ($resp) { $resp.Dispose() }
    }
  }
  throw 'Too many redirects'
}

# The public key that signs the releases of Veridger (fingerprint SHA256:90aUgyIDSjyLTOGzmcjGSPbJy+mh0GEVw5nc4eY3Vkk). The
# private key is a secret of the release workflow and is in no repository. Every installer and updater pins this one key
# and nothing can replace it: no option, no environment variable.
$releaseSigningKey = 'ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJKpQs7Sib1tZF0cO9jINTPO3bWnHDCak/LqT6kH97Qr veridger-release-signing'

# --- begin child process ---
# Invoke-ChildProcess <program> <arguments> <stdin file or $null> <stdout file> <stderr file> <seconds>: runs the program without a
# shell and returns its exit code once it has exited; its output goes to the two files. The wait is the exit of the process itself
# (WaitForExit), never a poll: Start-Process -Wait checks the process tree once a second. A program that outlives <seconds> is
# ended and the call throws. The same block is in install.cmd, install-hook.cmd and veridger-updater.cmd.
function Invoke-ChildProcess($program, $arguments, $stdinFile, $stdoutFile, $stderrFile, $seconds) {
  $utf8 = New-Object System.Text.UTF8Encoding($false)
  $info = New-Object System.Diagnostics.ProcessStartInfo
  $info.FileName = $program
  $info.Arguments = $arguments
  $info.UseShellExecute = $false
  $info.CreateNoWindow = $true
  $info.RedirectStandardInput = $true
  $info.RedirectStandardOutput = $true
  $info.RedirectStandardError = $true
  $info.StandardOutputEncoding = $utf8
  $info.StandardErrorEncoding = $utf8
  # Windows PowerShell writes the standard input through a writer of the console input encoding, which puts its preamble (the
  # UTF-8 byte order mark under code page 65001) into the pipe as it starts the process: the child is started under the same code
  # page without a preamble, so the bytes of the file reach it unchanged
  $consoleInput = [Console]::InputEncoding
  if ($consoleInput.GetPreamble().Length -gt 0) { [Console]::InputEncoding = $utf8 }
  try {
    $process = [System.Diagnostics.Process]::Start($info)
  } finally {
    if ($consoleInput.GetPreamble().Length -gt 0) { [Console]::InputEncoding = $consoleInput }
  }
  try {
    $out = $process.StandardOutput.ReadToEndAsync()
    $err = $process.StandardError.ReadToEndAsync()
    try {
      if ($stdinFile) {
        $bytes = [System.IO.File]::ReadAllBytes($stdinFile)
        $process.StandardInput.BaseStream.Write($bytes, 0, $bytes.Length)
      }
      $process.StandardInput.Close()
    } catch [System.IO.IOException] {
      # the program closed its input before reading all of it; its exit code says what it made of that
      $null = $_
    }
    if (-not $process.WaitForExit([int]$seconds * 1000)) {
      # the whole tree: Kill($true) where the runtime has it (PowerShell 7), else taskkill /T (Windows PowerShell 5.1)
      try {
        $process.Kill($true)
      } catch [System.Management.Automation.MethodException] {
        $null = & (Join-Path ([Environment]::SystemDirectory) 'taskkill.exe') /PID $process.Id /T /F 2>&1
      } catch [System.InvalidOperationException] {
        # it exited in the meantime
        $null = $_
      }
      $null = $process.WaitForExit(10000)
      throw ((Split-Path -Leaf $program) + ' did not finish within ' + $seconds + ' seconds and was ended')
    }
    $process.WaitForExit()
    [System.IO.File]::WriteAllText($stdoutFile, $out.Result, $utf8)
    [System.IO.File]::WriteAllText($stderrFile, $err.Result, $utf8)
    return $process.ExitCode
  } finally {
    $process.Dispose()
  }
}
# --- end child process ---

# Test-ReleaseSignature <SHA256SUMS> <SHA256SUMS.sig>: returns only when the file is signed by the release key in the namespace
# veridger-release; otherwise it throws the reason. No signature, a damaged or forged one, the signature of another key or
# namespace, a changed SHA256SUMS, or no ssh-keygen.exe all fail, and nothing is installed after a failure. ssh-keygen.exe is
# taken from the System32\OpenSSH folder of Windows only (the system folder that Windows names, not a variable of the
# environment), never from the PATH, because these scripts run with administrator rights. The bytes of SHA256SUMS go to
# ssh-keygen unchanged (a redirected file, not a PowerShell pipeline). The files that
# ssh-keygen needs and writes have fixed names in $work, the folder that only SYSTEM and the administrators can use (the
# updater runs as SYSTEM: a file of the shared temporary folder could be planted by any user).
function Test-ReleaseSignature($sumsFile, $sigFile) {
  $sshKeygen = Join-Path ([Environment]::SystemDirectory) 'OpenSSH\ssh-keygen.exe'
  if (-not (Test-Path -LiteralPath $sshKeygen -PathType Leaf)) {
    throw 'ssh-keygen.exe was not found in the System32\OpenSSH folder of Windows. It is part of the OpenSSH Client, an optional feature of Windows (Settings, Apps, Optional features). Add it and run this again. The PATH is not searched.'
  }
  if (-not (Test-Path -LiteralPath $sigFile -PathType Leaf) -or (Get-Item -LiteralPath $sigFile).Length -eq 0) {
    throw 'The release is not signed: SHA256SUMS.sig is missing or empty, and an unsigned release is not installed.'
  }
  $allowed = Join-Path $work 'allowed-signers'
  $stdout = Join-Path $work 'ssh-keygen.out'
  $stderr = Join-Path $work 'ssh-keygen.err'
  try {
    [System.IO.File]::WriteAllText($allowed, ('veridger-release namespaces="veridger-release" ' + $releaseSigningKey + [char]10), [System.Text.UTF8Encoding]::new($false))
    $arguments = '-Y verify -f "' + $allowed + '" -I veridger-release -n veridger-release -s "' + $sigFile + '"'
    $exitCode = Invoke-ChildProcess $sshKeygen $arguments $sumsFile $stdout $stderr 120
    if ($exitCode -ne 0) {
      $detail = ''
      foreach ($file in @($stderr, $stdout)) {
        if (-not $detail) { $first = Get-Content -LiteralPath $file -TotalCount 1 -ErrorAction SilentlyContinue; if ($first) { $detail = [string]$first } }
      }
      throw ('The signature of SHA256SUMS is not valid for the Veridger release key: the release is not installed (ssh-keygen said: ' + $detail + '; OpenSSH 8.0 or newer is required).')
    }
  } finally {
    Remove-Item -LiteralPath $allowed, $stdout, $stderr -Force -ErrorAction SilentlyContinue
  }
}

# Test-ReleaseVersion <SHA256SUMS> <expected tag, or latest>: the first line of a signed SHA256SUMS is "# veridger-release vX.Y.Z".
# It binds the signature to one release, so that the signed files of an older release cannot be put into a newer one. It must
# name the expected tag; with 'latest' it must name a release, whichever. Returns the tag, or throws the reason.
function Test-ReleaseVersion($sumsFile, $expected) {
  $reader = New-Object System.IO.StreamReader($sumsFile)
  try { $first = $reader.ReadLine() } finally { $reader.Dispose() }
  if ($null -eq $first -or -not ($first -match '^# veridger-release (v[0-9]+\.[0-9]+\.[0-9]+)$')) {
    throw 'The signed SHA256SUMS does not name its release (its first line is not ''# veridger-release vX.Y.Z''): the release is not installed.'
  }
  $tag = $Matches[1]
  if ($expected -ne 'latest' -and $tag -ne $expected) {
    throw ('The signed SHA256SUMS belongs to release ' + $tag + ', not to ' + $expected + ': the release is not installed.')
  }
  return $tag
}

# Get-InstalledVersion <lib>: the version of the installation, from .installed-version, else from the manifest of an installed jar;
# '' when the folder holds none of them. A version file that names no version X.Y.Z, or a jar whose manifest cannot be read, is
# an error: the version is the floor that keeps an older release out, and no unknown floor lets one in.
function Get-InstalledVersion($libDir) {
  $vf = Join-Path $libDir '.installed-version'
  if ((Test-Path -LiteralPath $vf -PathType Leaf) -and -not (Test-IsReparse $vf)) {
    $v = (Get-Content -LiteralPath $vf -Raw).Trim()
    if ($v -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$') { throw ($vf + ' names no version X.Y.Z') }
    return $v
  }
  foreach ($j in @('ledger-admin-web.jar', 'ledger-cli.jar')) {
    $jp = Join-Path $libDir $j
    if ((Test-Path -LiteralPath $jp -PathType Leaf) -and -not (Test-IsReparse $jp)) {
      try {
        $z = [System.IO.Compression.ZipFile]::OpenRead($jp)
      } catch {
        throw ('The version of ' + $jp + ' could not be read: ' + $_.Exception.Message)
      }
      try {
        $e = $z.GetEntry('META-INF/MANIFEST.MF')
        if ($e) {
          $sr = New-Object System.IO.StreamReader($e.Open())
          try {
            while ($null -ne ($ln = $sr.ReadLine())) {
              if ($ln -match '^Implementation-Version:\s*([0-9]+\.[0-9]+\.[0-9]+)') { return $Matches[1] }
            }
          } finally { $sr.Dispose() }
        }
      } finally { $z.Dispose() }
    }
  }
  return ''
}

# Invoke-ServiceStep <WinSW executable> <arguments>: one step of a rollback (stop or start a service). A step that fails is
# written as a warning and the rollback goes on with the next one.
function Invoke-ServiceStep($exe, [string[]]$stepArguments) {
  $step = (Split-Path -Leaf $exe) + ' ' + ($stepArguments -join ' ')
  try {
    & $exe @stepArguments | Out-Null
    if ($LASTEXITCODE -ne 0) { Write-Warning ($step + ' ended with exit code ' + $LASTEXITCODE) }
  } catch {
    Write-Warning ($step + ' could not run: ' + $_.Exception.Message)
  }
}

# Write-ChildOutput <files>: what a child wrote, for the log of the task.
function Write-ChildOutput([string[]]$files) {
  foreach ($f in $files) {
    if (Test-Path -LiteralPath $f -PathType Leaf) {
      $text = [System.IO.File]::ReadAllText($f, [System.Text.UTF8Encoding]::new($false))
      if ($text.Length -gt 0) { [Console]::Error.Write($text) }
    }
  }
}

# Remove-SafeFile: for files of the lib folder only, which the service cannot write (the recovery marker).
function Remove-SafeFile($p) {
  if (-not (Test-IsReparse $p) -and (Test-Path -LiteralPath $p -PathType Leaf)) {
    Remove-Item -LiteralPath $p -Force -ErrorAction SilentlyContinue
  }
}

# --- begin schema preflight ---
function Format-PreflightFailure($errFile) {
  $fallback = 'Schema preflight failed; see the host updater log'
  if (-not (Test-Path -LiteralPath $errFile -PathType Leaf)) { return $fallback }
  $first = ''
  $pref = ''
  foreach ($raw in [System.IO.File]::ReadAllLines($errFile, [System.Text.UTF8Encoding]::new($false))) {
    $line = [regex]::Replace($raw, '[\x00-\x1F\x7F]', ' ').Trim()
    if ($line.Length -eq 0 -or $line -eq 'host-update:') { continue }
    if ($first.Length -eq 0) { $first = $line }
    if ($pref.Length -eq 0 -and $line.StartsWith('host-update: ', [System.StringComparison]::Ordinal)) {
      $candidate = $line.Substring(13).Trim()
      if ($candidate.Length -gt 0) { $pref = $candidate }
    }
  }
  $detail = if ($pref.Length -gt 0) { $pref } else { $first }
  if ($detail.Length -eq 0) { return $fallback }
  if ($detail.Length -gt 200) { $detail = $detail.Substring(0, 200) }
  return 'Schema preflight failed: ' + $detail
}

function Invoke-SchemaPreflight($javaPath, $cliJar, $libDir, $workDir, $etcPath) {
  $planOut = Join-Path $workDir 'plan.out'
  $planErr = Join-Path $workDir 'plan.err'
  $quote = { param($v) '"' + [regex]::Replace([string]$v, '(\\*)$', '$1$1') + '"' }
  $arguments = '-jar ' + (& $quote $cliJar) + ' host-update plan ' + (& $quote ('--lib=' + $libDir)) + ' ' + (& $quote ('--candidate=' + $workDir)) + ' ' + (& $quote ('--etc=' + $etcPath))
  try {
    $exitCode = Invoke-ChildProcess $javaPath $arguments $null $planOut $planErr 600
    if (Test-Path -LiteralPath $planErr -PathType Leaf) {
      $errText = [System.IO.File]::ReadAllText($planErr, [System.Text.UTF8Encoding]::new($false))
      if ($errText.Length -gt 0) { [Console]::Error.Write($errText) }
    }
    $outText = ''
    if (Test-Path -LiteralPath $planOut -PathType Leaf) {
      $outText = [System.IO.File]::ReadAllText($planOut, [System.Text.UTF8Encoding]::new($false)).Trim()
    }
    if ($exitCode -ne 0) {
      throw (Format-PreflightFailure $planErr)
    }
    if ($outText -notin @('JARS_ONLY', 'MIGRATE')) {
      throw 'Invalid schema update plan'
    }
    return $outText
  } finally {
    Remove-Item -LiteralPath $planOut, $planErr -Force -ErrorAction SilentlyContinue
  }
}
# --- end schema preflight ---

$work = Join-Path $lib ('.veridger-upd-' + [guid]::NewGuid().ToString('N'))
$targetVer = ''
$updPin = $null
$stagedPin = $null
try {
  New-Item -ItemType Directory -Force -Path $work | Out-Null
  $acl = New-Object System.Security.AccessControl.DirectorySecurity
  $acl.SetAccessRuleProtection($true, $false)
  $acl.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule((New-Object System.Security.Principal.SecurityIdentifier 'S-1-5-18'), 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
  $acl.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule((New-Object System.Security.Principal.SecurityIdentifier 'S-1-5-32-544'), 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
  Set-Acl -Path $work -AclObject $acl

  # the work folder is closed: the compiler of the helper and the signature check write only there from now on
  Initialize-PinnedHelper $work
  $updPin = Open-PinnedFolder $upd

  $reqCopy = Join-Path $work 'request.properties'
  $reqCopied = Copy-PinnedFile $updPin 'request.properties' $reqCopy 65536
  if ($reqCopied -eq 'TOO_LARGE') { throw 'request.properties exceeds size cap' }
  if ($reqCopied -ne 'OK') { throw 'request.properties is missing or is not a regular file' }
  $props = @{}
  foreach ($l in Get-Content -LiteralPath $reqCopy) {
    if ($l -match '^([^#][^=]*)=(.*)$') { $props[$Matches[1].Trim()] = $Matches[2].Trim() }
  }
  $rawVer = [string]$props['targetVersion']
  if ($rawVer -notmatch '^[0-9]+\.[0-9]+\.[0-9]+$') { throw 'Invalid targetVersion' }
  $targetVer = $rawVer

  $recovery = Join-Path $lib '.schema-update-in-progress'
  if (Test-Path -LiteralPath $recovery) {
    Write-Status 'RECOVERY_REQUIRED' $targetVer "Resolve the previous schema update using $recovery before retrying"
    Remove-RequestFile
    exit 1
  }

  $installedVer = Get-InstalledVersion $lib
  if ($installedVer -and ([version]$targetVer -le [version]$installedVer)) {
    throw ('targetVersion ' + $targetVer + ' must be newer than installed version ' + $installedVer)
  }

  $sumsFile = Join-Path $work 'SHA256SUMS'
  $sumsUrl = 'https://github.com/' + $repo + '/releases/download/v' + $targetVer + '/SHA256SUMS'
  Invoke-HttpsDownload $sumsUrl $sumsFile 1048576
  $sigFile = Join-Path $work 'SHA256SUMS.sig'
  try { Invoke-HttpsDownload ($sumsUrl + '.sig') $sigFile 16384 } catch { throw ('The release is not signed: SHA256SUMS.sig could not be fetched (' + $_.Exception.Message + ')') }
  # nothing of SHA256SUMS is used before the signature is verified with the pinned release key
  Test-ReleaseSignature $sumsFile $sigFile
  # the signed SHA256SUMS has to be the one of the requested release: signed files of an older release do not do
  $null = Test-ReleaseVersion $sumsFile ('v' + $targetVer)
  $sums = @{}
  foreach ($l in Get-Content -LiteralPath $sumsFile) {
    if ($l -match '^([0-9a-fA-F]{64})\s+\*?([A-Za-z0-9._-]+)$') {
      $k = $Matches[2]
      if ($sums.ContainsKey($k)) { throw ('Duplicate SHA256SUMS entry: ' + $k) }
      $sums[$k] = $Matches[1].ToLowerInvariant()
    }
  }

  $jars = @('ledger-cli.jar', 'ledger-mcp-server.jar', 'ledger-admin-web.jar')
  # the staged folder is held for the rest of the run: it cannot be renamed, deleted or replaced by a junction
  try { $stagedPin = Open-PinnedFolder $staged } catch { throw ('Missing or symlinked staged directory: ' + $_.Exception.Message) }
  foreach ($j in $jars) {
    $wf = Join-Path $work $j
    $copied = Copy-PinnedFile $stagedPin $j $wf 268435456
    if ($copied -eq 'TOO_LARGE') { throw ('Oversized staged jar: ' + $j) }
    if ($copied -ne 'OK') { throw ('Missing or symlinked staged jar: ' + $j) }
    if (-not $sums.ContainsKey($j)) { throw ('SHA256SUMS missing entry for ' + $j) }
    $actual = (Get-FileHash -LiteralPath $wf -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne ([string]$props['sha256.' + $j]).ToLowerInvariant() -or $actual -ne $sums[$j]) { throw ('SHA-256 mismatch for ' + $j) }
  }

  $javaFile = Join-Path $lib '.updater-java'
  if (Test-IsReparse $javaFile) { throw 'Refused reparse point at Java configuration' }
  if (-not (Test-Path -LiteralPath $javaFile -PathType Leaf)) { throw 'Missing pinned Java configuration (.updater-java)' }
  $java = [System.IO.File]::ReadAllText($javaFile).Trim()
  if ([string]::IsNullOrWhiteSpace($java) -or -not [System.IO.Path]::IsPathRooted($java)) { throw 'Invalid pinned Java path in .updater-java' }
  if (Test-IsReparse $java) { throw 'Refused reparse point at pinned Java executable' }
  if (-not (Test-Path -LiteralPath $java -PathType Leaf)) { throw ('Missing pinned Java executable: ' + $java) }
  $cli = Join-Path $lib 'ledger-cli.jar'
  $plan = Invoke-SchemaPreflight $java $cli $lib $work $etcDir
  $stamp = (Get-Date).ToUniversalTime().ToString('yyyyMMddTHHmmssZ')
  $backup = Join-Path $lib ('backup-' + $stamp + '.' + [guid]::NewGuid().ToString('N').Substring(0, 8))
  New-Item -ItemType Directory -Path $backup | Out-Null
  $svcExe = Join-Path $lib ($name + '.exe')
  $adminExe = Join-Path $lib ($name + '-admin.exe')
  foreach ($j in $jars) {
    $cur = Join-Path $lib $j
    Copy-Item -LiteralPath $cur -Destination (Join-Path $backup $j)
  }
  $schemaStarted = $false
  $replacing = $false
  try {
    foreach ($service in @($name, "$name-admin")) {
      $instanceService = Get-Service -Name $service
      if ($instanceService.Status -ne 'Stopped') {
        Stop-Service -InputObject $instanceService -ErrorAction Stop
        $instanceService.WaitForStatus('Stopped', [TimeSpan]::FromSeconds(60))
      }
    }
    $recoveryCli = Join-Path $backup 'ledger-cli.jar'
    # the backup and the migration are run by the ledger-cli.jar of the installation, which may be of an older release: each has
    # a time limit of its own here, a quarter of an hour above the limit of its database command (4 and 2 hours)
    $quoteArgument = { param($v) '"' + [regex]::Replace([string]$v, '(\\*)$', '$1$1') + '"' }
    $stepOut = Join-Path $work 'host-update.out'
    $stepErr = Join-Path $work 'host-update.err'
    if ($plan -eq 'MIGRATE') {
      $backupArguments = '-jar ' + (& $quoteArgument $recoveryCli) + ' host-update backup ' + (& $quoteArgument "--lib=$lib") + ' ' + (& $quoteArgument "--backup=$backup")
      try {
        $backupExit = Invoke-ChildProcess $java $backupArguments $null $stepOut $stepErr 15300
      } finally {
        Write-ChildOutput @($stepOut, $stepErr)
      }
      if ($backupExit -ne 0) { throw "Database backup failed; see $backup\backup.log" }
      [System.IO.File]::WriteAllLines($recovery, @("target=$targetVer", "backup=$backup"))
    }
    $replacing = $true
    foreach ($j in $jars) { Copy-Item -LiteralPath (Join-Path $work $j) -Destination (Join-Path $lib $j) -Force }
    if ($plan -eq 'MIGRATE') {
      $schemaStarted = $true
      $migrateArguments = '-jar ' + (& $quoteArgument $recoveryCli) + ' host-update migrate ' + (& $quoteArgument "--lib=$lib") + ' ' + (& $quoteArgument "--candidate=$lib") + ' ' + (& $quoteArgument "--backup=$backup")
      try {
        $migrateExit = Invoke-ChildProcess $java $migrateArguments $null $stepOut $stepErr 8100
      } finally {
        Write-ChildOutput @($stepOut, $stepErr)
      }
      if ($migrateExit -ne 0) { throw 'Database migration failed' }
    }
    & $svcExe start | Out-Null
    if ($LASTEXITCODE -ne 0) { throw ('Could not start ' + $name) }
    & $adminExe start | Out-Null
    if ($LASTEXITCODE -ne 0) { throw ('Could not start ' + $name + '-admin') }
    foreach ($port in @($mcpPort, $adminPort)) {
      $ok = $false
      $lastHealth = 'no answer'
      for ($i = 0; $i -lt 30; $i++) {
        try {
          $r = Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 -Uri ('http://127.0.0.1:' + $port + '/healthz')
          if ($r.Content -like '*"status":"UP"*') { $ok = $true; break }
          $lastHealth = 'the answer was not UP'
        } catch [System.Net.WebException] {
          # the service is still starting: the next try comes a second later
          $lastHealth = $_.Exception.Message
        }
        Start-Sleep -Seconds 1
      }
      if (-not $ok) { throw ('/healthz on port ' + $port + ' did not return UP within 30s (last: ' + $lastHealth + ')') }
    }
    [System.IO.File]::WriteAllText((Join-Path $lib '.installed-version'), ($targetVer + [Environment]::NewLine), [System.Text.UTF8Encoding]::new($false))
    Remove-SafeFile $recovery
  } catch {
    $err = $_.Exception.Message
    if ($schemaStarted) {
      Invoke-ServiceStep $svcExe @('stop', '/stopwait')
      Invoke-ServiceStep $adminExe @('stop', '/stopwait')
      Write-Status 'RECOVERY_REQUIRED' $targetVer "$err. Database backup and logs: $backup"
    } else {
      if ($replacing) {
        Invoke-ServiceStep $svcExe @('stop', '/stopwait')
        Invoke-ServiceStep $adminExe @('stop', '/stopwait')
        foreach ($j in $jars) {
          Copy-Item -LiteralPath (Join-Path $backup $j) -Destination (Join-Path $lib $j) -Force
        }
      }
      Invoke-ServiceStep $svcExe @('start')
      Invoke-ServiceStep $adminExe @('start')
      Remove-SafeFile $recovery
      if ($replacing) { Write-Status 'ROLLED_BACK' $targetVer $err }
      else { Write-Status 'FAILED' $targetVer $err }
    }
    Remove-RequestFile
    exit 1
  }
  try {
    Write-Status 'SUCCEEDED' $targetVer 'Updated and verified both /healthz endpoints'
    foreach ($f in ($jars + @('SHA256SUMS'))) { $null = Remove-PinnedFile $stagedPin $f }
    Remove-RequestFile
  } catch {
    Write-Warning ('Update succeeded but could not finalize the queue: ' + $_.Exception.Message)
    Remove-RequestFile
  }
} catch {
  # without the held etc\update nothing there may be touched (no status, no removal of the request): the task result shows it
  if ($null -eq $updPin) { [Console]::Error.WriteLine('Veridger host updater: ' + $_.Exception.Message) }
  Write-Status 'FAILED' $targetVer $_.Exception.Message
  Remove-RequestFile
  exit 1
} finally {
  if ($null -ne $stagedPin) { $stagedPin.Dispose() }
  if ($null -ne $updPin) { $updPin.Dispose() }
  if ([IO.Path]::GetDirectoryName($work) -eq $lib -and -not (Test-IsReparse $work) -and (Test-Path -LiteralPath $work)) {
    Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
  }
  $lock.Dispose()
}
