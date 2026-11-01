const fs = require('node:fs/promises');
const path = require('node:path');
const {NtExecutable, NtExecutableResource, Resource, Data} = require('resedit');

// Avoid a second in-place PE rewrite after ASAR integrity is added on Windows.
// Internal previews are unsigned; signed releases need a separate signing hook.
module.exports = async context => {
    if (context.electronPlatformName !== 'win32') return;
    const info = context.packager.appInfo;
    const target = path.join(context.appOutDir, `${info.productFilename}.exe`);
    const executable = NtExecutable.from(await fs.readFile(target));
    const resources = NtExecutableResource.from(executable);
    const version = Resource.VersionInfo.fromEntries(resources.entries)[0];
    const language = version.getAllLanguagesForStringValues()[0];
    version.setFileVersion(info.version); version.setProductVersion(info.version);
    version.setStringValues(language, {ProductName: info.productName, FileDescription: info.productName,
        CompanyName: 'UData', InternalName: info.productFilename, OriginalFilename: `${info.productFilename}.exe`,
        FileVersion: info.version, ProductVersion: info.version, LegalCopyright: 'UData'});
    version.outputToResourceEntries(resources.entries);
    const icon = Data.IconFile.from(await fs.readFile(path.join(__dirname, 'icon.ico')));
    Resource.IconGroupEntry.replaceIconsForResource(resources.entries, 1, language.lang, icon.icons.map(item => item.data));
    resources.outputResource(executable);
    const temp = `${target}.resource-edit`;
    try {
        await fs.writeFile(temp, Buffer.from(executable.generate()));
        for (let attempt = 0; ; attempt++) {
            try { await fs.rename(temp, target); break; }
            catch (error) {
                if (!['EPERM', 'EBUSY', 'UNKNOWN'].includes(error.code) || attempt >= 29) throw error;
                await new Promise(resolve => setTimeout(resolve, 1000));
            }
        }
    }
    finally { await fs.rm(temp, {force: true}); }
};
