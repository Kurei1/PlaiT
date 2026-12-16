fn main() {
    #[cfg(windows)]
    {
        println!("cargo:rerun-if-changed=../../installer/plait.ico");
        let mut res = winresource::WindowsResource::new();
        res.set_icon("../../installer/plait.ico");
        res.set("ProductName", "PlaiT PC");
        res.set("FileDescription", "PlaiT PC — Aurora Audio Player");
        res.compile().expect("failed to compile Windows icon resource");
    }
}
