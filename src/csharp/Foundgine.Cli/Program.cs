using Foundgine.Cli;

try
{
    return args switch
    {
        ["init", .. var rest] => InitCommand.Run(new Options(rest, ["--path", "--lang", "--name", "--from"], ["--yes", "--dry-run", "--generate"])),
        ["generate", .. var rest] => GenerateCommand.Run(new Options(rest, ["--path"], ["--yes", "--force", "--dry-run"])),
        [] => Menu(),
        _ => throw new CliException("usage: foundgine <init|generate> [options]")
    };
}
catch (Exception e) when (e is CliException or IOException or UnauthorizedAccessException or InvalidDataException
    or YamlDotNet.Core.YamlException)
{
    Console.Error.WriteLine($"error: {e.Message}");
    return 2;
}

static int Menu()
{
    Console.WriteLine("[1] Create a workspace (YAML)\n[2] Generate projects from the YAML");
    Console.Write("Choose [1]: ");
    return Console.ReadLine()?.Trim() switch
    {
        null or "" or "1" => InitCommand.Run(new Options([], [], [])),
        "2" => GenerateCommand.Run(new Options([], [], [])),
        _ => throw new CliException("choose 1 or 2")
    };
}
