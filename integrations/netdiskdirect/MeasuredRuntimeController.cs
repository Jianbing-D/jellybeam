using Jellyfin.Data.Enums;
using Jellyfin.Database.Implementations.Enums;
using MediaBrowser.Model.Library;
using System;
using System.Threading;
using System.Threading.Tasks;
using Jellyfin.Api.Extensions;
using Microsoft.AspNetCore.Authorization;
using Microsoft.AspNetCore.Mvc;
using MediaBrowser.Controller.Library;
using MediaBrowser.Controller.Entities;
using MediaBrowser.Controller.Entities.Movies;
using MediaBrowser.Controller.Entities.TV;
using MediaBrowser.Controller.ClientEvent;
using MediaBrowser.Model.Entities;

namespace Nas.Jellyfin.NetDiskDirect;

[ApiController, Authorize, Route("NetDiskDirect/Items")]
public sealed class MeasuredRuntimeController : ControllerBase
{
    private readonly ILibraryManager library;
    private readonly IUserManager users;
    private static readonly SemaphoreSlim Writes = new(1, 1);
    public MeasuredRuntimeController(ILibraryManager library, IUserManager users) =>
        (this.library, this.users) = (library, users);

    private static bool Eligible(BaseItem? item, global::Jellyfin.Database.Implementations.Entities.User user)
    {
        if (item is not (Movie or Episode) || !item.IsVisible(user) || item.GetPlayAccess(user) != PlayAccess.Full) return false;
        var path = item.Path ?? "";
        return path.EndsWith(".strm", StringComparison.OrdinalIgnoreCase) &&
            (path.StartsWith("/jf-media/网盘/夸克网盘/", StringComparison.Ordinal) ||
             path.StartsWith("/jf-media/网盘/中国移动云盘/", StringComparison.Ordinal) ||
             path.StartsWith("/jf-media/网盘/115网盘/", StringComparison.Ordinal));
    }

    [HttpGet("{id:guid}/MeasuredRuntime")]
    public IActionResult Status(Guid id)
    {
        var user = users.GetUserById(User.GetUserId());
        if (user is null) return Unauthorized();
        var item = library.GetItemById(id);
        return Eligible(item, user) && !(item!.RunTimeTicks > 0) ? Ok(new { needsRuntime = true }) : NoContent();
    }

    [HttpPost("{id:guid}/MeasuredRuntime")]
    public async Task<IActionResult> Record(Guid id, [FromQuery] Guid source, [FromQuery] long ticks, CancellationToken ct)
    {
        if (id != source || ticks < TimeSpan.TicksPerSecond || ticks > TimeSpan.FromDays(7).Ticks)
            return BadRequest();
        var user = users.GetUserById(User.GetUserId());
        if (user is null || !User.Identity!.IsAuthenticated) return Unauthorized();
        var devices = (Environment.GetEnvironmentVariable("NETDISKDIRECT_DEVICE_IDS") ?? "")
            .Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        if (!Array.Exists(devices, device => device.Equals(User.GetDeviceId(), StringComparison.Ordinal)))
            return Forbid();
        await Writes.WaitAsync(ct);
        try
        {
            var item = library.GetItemById(id);
            if (!Eligible(item, user)) return NotFound();
            if (item!.RunTimeTicks > 0) return NoContent();
            var prior = item.RunTimeTicks;
            item.RunTimeTicks = ticks;
            try { await library.UpdateItemAsync(item, item.GetParent(), ItemUpdateType.MetadataEdit, CancellationToken.None); }
            catch { item.RunTimeTicks = prior; throw; }
            Console.WriteLine($"NetDiskDirect measured runtime saved item={id:N} ticks={ticks}");
            return NoContent();
        }
        finally { Writes.Release(); }
    }
}
