using System;
using System.Runtime.InteropServices;

// Use the COM connector shipped with the selected platform, without changing COM registration.
public static class EdtIbcmdComConnector {
    public static System.Threading.Mutex AcquireLease(string target) {
        byte[] hash;
        using (var sha = System.Security.Cryptography.SHA256.Create())
            hash = sha.ComputeHash(System.Text.Encoding.UTF8.GetBytes(target));
        var mutex = new System.Threading.Mutex(false, "Global\\EDT.Ibcmd.Init." + BitConverter.ToString(hash).Replace("-", ""));
        bool acquired;
        try { acquired = mutex.WaitOne(0); }
        catch (System.Threading.AbandonedMutexException) { acquired = true; }
        if (!acquired) { mutex.Dispose(); throw new InvalidOperationException("Another initialization process owns this SQL target"); }
        return mutex;
    }
    public static System.Threading.Tasks.Task<string> ReadLineAsync() {
        // Console.In.ReadLineAsync can block synchronously in Windows PowerShell/.NET Framework.
        return System.Threading.Tasks.Task.Run(() => Console.In.ReadLine());
    }
    [DllImport("kernel32", CharSet=CharSet.Unicode, SetLastError=true)]
    private static extern IntPtr LoadLibraryEx(string file, IntPtr reserved, uint flags);
    [DllImport("kernel32", CharSet=CharSet.Ansi, ExactSpelling=true)]
    private static extern IntPtr GetProcAddress(IntPtr module, string name);
    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate int GetFactory(ref Guid clsid, ref Guid iid, out IntPtr factory);
    [ComImport, Guid("00000001-0000-0000-C000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IFactory {
        [PreserveSig] int CreateInstance(IntPtr outer, ref Guid iid,
            [MarshalAs(UnmanagedType.Interface)] out object instance);
        [PreserveSig] int LockServer(bool value);
    }
    public static object Create(string file) {
        IntPtr module = LoadLibraryEx(file, IntPtr.Zero, 8);
        if (module == IntPtr.Zero) throw new System.ComponentModel.Win32Exception();
        IntPtr entry = GetProcAddress(module, "DllGetClassObject");
        if (entry == IntPtr.Zero) throw new InvalidOperationException("COM class factory is unavailable");
        GetFactory get = (GetFactory)Marshal.GetDelegateForFunctionPointer(entry, typeof(GetFactory));
        Guid clsid = new Guid("181E893D-73A4-4722-B61D-D604B3D67D47");
        Guid factoryId = new Guid("00000001-0000-0000-C000-000000000046");
        Guid dispatch = new Guid("00020400-0000-0000-C000-000000000046");
        IntPtr pointer;
        Marshal.ThrowExceptionForHR(get(ref clsid, ref factoryId, out pointer));
        IFactory factory = (IFactory)Marshal.GetObjectForIUnknown(pointer);
        Marshal.Release(pointer);
        object instance;
        Marshal.ThrowExceptionForHR(factory.CreateInstance(IntPtr.Zero, ref dispatch, out instance));
        return instance;
    }
}
